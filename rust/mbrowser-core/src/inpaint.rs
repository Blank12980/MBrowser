use std::cmp::Reverse;
use std::collections::BinaryHeap;

const KNOWN: u8 = 0;
const BAND: u8 = 1;
const INSIDE: u8 = 2;
const MAX_INPAINT_PIXELS: usize = 4_194_304;
const INF_DIST: f32 = 1.0e6;

#[derive(Copy, Clone, Eq, PartialEq, Ord, PartialOrd)]
struct HeapItem(u32, usize);

impl HeapItem {
    #[inline]
    fn new(dist: f32, idx: usize) -> Self {
        Self(dist.max(0.0).to_bits(), idx)
    }
}

#[inline]
fn solve_quad(t1: f32, t2: f32) -> f32 {
    if !t1.is_finite() && !t2.is_finite() {
        return INF_DIST;
    }
    if !t1.is_finite() {
        return t2 + 1.0;
    }
    if !t2.is_finite() {
        return t1 + 1.0;
    }
    let diff = t1 - t2;
    if diff.abs() >= 1.0 {
        t1.min(t2) + 1.0
    } else {
        0.5 * (t1 + t2 + (2.0 - diff * diff).max(0.0).sqrt())
    }
}

#[inline]
#[allow(clippy::too_many_arguments)]
fn known_min_axis(t: &[f32], flag: &[u8], w: usize, h: usize, x: isize, y: isize, dx: isize, dy: isize) -> f32 {
    let mut best = f32::INFINITY;
    for s in [-1isize, 1isize] {
        let nx = x + s * dx;
        let ny = y + s * dy;
        if nx >= 0 && ny >= 0 && (nx as usize) < w && (ny as usize) < h {
            let nidx = ny as usize * w + nx as usize;
            if flag[nidx] == KNOWN {
                best = best.min(t[nidx]);
            }
        }
    }
    best
}

fn solve_eikonal(t: &[f32], flag: &[u8], w: usize, h: usize, x: usize, y: usize) -> f32 {
    let tx = known_min_axis(t, flag, w, h, x as isize, y as isize, 1, 0);
    let ty = known_min_axis(t, flag, w, h, x as isize, y as isize, 0, 1);
    solve_quad(tx, ty)
}

#[allow(clippy::too_many_arguments)]
fn inpaint_pixel(
    buf: &[u8],
    t: &[f32],
    flag: &[u8],
    w: usize,
    h: usize,
    px: usize,
    py: usize,
    radius: isize,
    navier_stokes: bool,
) -> [u8; 3] {
    let pidx = py * w + px;
    let grad_tx = if px > 0 && px + 1 < w && flag[pidx - 1] == KNOWN && flag[pidx + 1] == KNOWN {
        0.5 * (t[pidx + 1] - t[pidx - 1])
    } else {
        0.0
    };
    let grad_ty = if py > 0 && py + 1 < h && flag[pidx - w] == KNOWN && flag[pidx + w] == KNOWN {
        0.5 * (t[pidx + w] - t[pidx - w])
    } else {
        0.0
    };

    let y0 = (py as isize - radius).max(0) as usize;
    let y1 = (py as isize + radius).min(h as isize - 1) as usize;
    let x0 = (px as isize - radius).max(0) as usize;
    let x1 = (px as isize + radius).min(w as isize - 1) as usize;
    let r2 = (radius * radius) as f32;

    let mut sum_w = 0.0f32;
    let mut acc = [0.0f32; 3];
    let tp = t[pidx];

    for qy in y0..=y1 {
        let dy = py as f32 - qy as f32;
        for qx in x0..=x1 {
            let dx = px as f32 - qx as f32;
            let d2 = dx * dx + dy * dy;
            if d2 <= 0.0 || d2 > r2 {
                continue;
            }
            let qidx = qy * w + qx;
            let off = qidx * 4;
            if flag[qidx] != KNOWN || buf[off + 3] == 0 {
                continue;
            }
            let d = d2.sqrt();
            let dst = 1.0 / (d * d2);
            let lev = 1.0 / (1.0 + (tp - t[qidx]).abs());
            let mut weight = dst * lev;
            if navier_stokes {
                // Propagate along the isophote tangent perpendicular to grad(T).
                let dir = if grad_tx != 0.0 || grad_ty != 0.0 {
                    let gnorm = (grad_tx * grad_tx + grad_ty * grad_ty).sqrt();
                    let iso_x = -grad_ty / gnorm;
                    let iso_y = grad_tx / gnorm;
                    ((dx * iso_x + dy * iso_y).abs() / d).max(1.0e-3)
                } else {
                    1.0
                };
                weight *= dir;
            } else {
                let dir = if grad_tx != 0.0 || grad_ty != 0.0 {
                    ((dx * grad_tx + dy * grad_ty).abs() / d).max(1.0e-3)
                } else {
                    1.0
                };
                weight *= dir;
            }
            acc[0] += weight * buf[off] as f32;
            acc[1] += weight * buf[off + 1] as f32;
            acc[2] += weight * buf[off + 2] as f32;
            sum_w += weight;
        }
    }

    if sum_w <= 1.0e-12 {
        let off = pidx * 4;
        return [buf[off], buf[off + 1], buf[off + 2]];
    }
    [
        (acc[0] / sum_w).clamp(0.0, 255.0).round() as u8,
        (acc[1] / sum_w).clamp(0.0, 255.0).round() as u8,
        (acc[2] / sum_w).clamp(0.0, 255.0).round() as u8,
    ]
}

/// Telea Fast Marching Method (FMM) image inpainting on RGBA8888 buffers.
pub fn inpaint_rgba(
    rgba: &[u8],
    mask: &[u8],
    width: usize,
    height: usize,
    radius: usize,
    navier_stokes: bool,
) -> Vec<u8> {
    let Some(pixel_count) = width.checked_mul(height) else {
        return rgba.to_vec();
    };
    if width == 0
        || height == 0
        || pixel_count > MAX_INPAINT_PIXELS
        || rgba.len() != pixel_count * 4
        || mask.len() != pixel_count
    {
        return rgba.to_vec();
    }
    if !mask.iter().any(|&v| v != 0) {
        return rgba.to_vec();
    }

    let eff_radius = if navier_stokes {
        radius.saturating_add(1).clamp(2, 64) as isize
    } else {
        radius.clamp(2, 64) as isize
    };

    let mut out = rgba.to_vec();
    let mut flag = vec![KNOWN; pixel_count];
    let mut dist = vec![0.0f32; pixel_count];
    for (idx, &m) in mask.iter().enumerate() {
        if m != 0 {
            flag[idx] = INSIDE;
            dist[idx] = INF_DIST;
        }
    }

    let mut band = BinaryHeap::new();
    for y in 0..height {
        for x in 0..width {
            let idx = y * width + x;
            if flag[idx] != INSIDE {
                continue;
            }
            let touches_known = (x > 0 && flag[idx - 1] == KNOWN)
                || (x + 1 < width && flag[idx + 1] == KNOWN)
                || (y > 0 && flag[idx - width] == KNOWN)
                || (y + 1 < height && flag[idx + width] == KNOWN);
            if touches_known {
                flag[idx] = BAND;
                dist[idx] = 1.0;
                band.push(Reverse(HeapItem::new(1.0, idx)));
            }
        }
    }

    while let Some(Reverse(item)) = band.pop() {
        let idx = item.1;
        if flag[idx] != BAND || item.0 != dist[idx].max(0.0).to_bits() {
            continue;
        }
        flag[idx] = KNOWN;
        let px = idx % width;
        let py = idx / width;
        let rgb = inpaint_pixel(&out, &dist, &flag, width, height, px, py, eff_radius, navier_stokes);
        let off = idx * 4;
        out[off] = rgb[0];
        out[off + 1] = rgb[1];
        out[off + 2] = rgb[2];

        for (nx, ny) in [
            (px.wrapping_sub(1), py),
            (px + 1, py),
            (px, py.wrapping_sub(1)),
            (px, py + 1),
        ] {
            if nx >= width || ny >= height {
                continue;
            }
            let nidx = ny * width + nx;
            if flag[nidx] == KNOWN {
                continue;
            }
            let updated = solve_eikonal(&dist, &flag, width, height, nx, ny);
            if flag[nidx] == INSIDE || updated + 1.0e-4 < dist[nidx] {
                flag[nidx] = BAND;
                dist[nidx] = updated;
                band.push(Reverse(HeapItem::new(updated, nidx)));
            }
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::inpaint_rgba;

    #[test]
    fn fills_uniform_hole_and_leaves_unmasked_pixels_untouched() {
        let w = 12;
        let h = 12;
        let mut rgba = Vec::with_capacity(w * h * 4);
        let mut mask = vec![0u8; w * h];
        for y in 0..h {
            for x in 0..w {
                let is_hole = (4..=7).contains(&x) && (4..=7).contains(&y);
                if is_hole {
                    rgba.extend_from_slice(&[0, 0, 0, 255]);
                    mask[y * w + x] = 255;
                } else {
                    rgba.extend_from_slice(&[240, 220, 180, 255]);
                }
            }
        }
        let out = inpaint_rgba(&rgba, &mask, w, h, 3, false);
        assert_eq!(out.len(), rgba.len());
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                if mask[y * w + x] != 0 {
                    assert_eq!(&out[off..off + 4], &[240, 220, 180, 255]);
                } else {
                    assert_eq!(&out[off..off + 4], &rgba[off..off + 4]);
                }
            }
        }
    }

    #[test]
    fn interpolates_gradient_continuously_and_handles_invalid_inputs() {
        let w = 16;
        let h = 8;
        let mut rgba = Vec::with_capacity(w * h * 4);
        let mut mask = vec![0u8; w * h];
        for y in 0..h {
            for x in 0..w {
                let val = (x * 16).min(255) as u8;
                rgba.extend_from_slice(&[val, val, val, 200]);
                if (6..=9).contains(&x) && (2..=5).contains(&y) {
                    let base = rgba.len() - 4;
                    rgba[base] = 0;
                    rgba[base + 1] = 255;
                    rgba[base + 2] = 0;
                    mask[y * w + x] = 1;
                }
            }
        }
        let telea = inpaint_rgba(&rgba, &mask, w, h, 3, false);
        let ns = inpaint_rgba(&rgba, &mask, w, h, 3, true);
        let center = (3 * w + 7) * 4;
        assert!(telea[center] > 70 && telea[center] < 180);
        assert!(ns[center] > 70 && ns[center] < 180);
        assert_eq!(telea[center + 3], 200);

        assert!(inpaint_rgba(&[], &[], 0, 0, 3, false).is_empty());
        let bad = vec![1u8, 2, 3];
        assert_eq!(inpaint_rgba(&bad, &[1], 2, 2, 3, false), bad);
    }

    #[test]
    fn handles_max_radius_and_ignores_transparent_neighbors() {
        let w = 4;
        let h = 4;
        let mut rgba = vec![0u8; w * h * 4];
        let mut mask = vec![0u8; w * h];
        for y in 0..h {
            for x in 0..w {
                let off = (y * w + x) * 4;
                if x == 0 {
                    rgba[off..off + 4].copy_from_slice(&[255, 0, 0, 0]);
                } else {
                    rgba[off..off + 4].copy_from_slice(&[0, 0, 255, 255]);
                }
            }
        }
        let target = 1 + w;
        mask[target] = 1;
        rgba[target * 4..target * 4 + 4].copy_from_slice(&[0, 0, 0, 255]);
        let out = inpaint_rgba(&rgba, &mask, w, h, usize::MAX, true);
        assert_eq!(out[target * 4], 0);
        assert_eq!(out[target * 4 + 2], 255);
    }

    #[test]
    fn handles_empty_mask_full_mask_and_zero_radius() {
        let rgba = vec![10, 20, 30, 255, 40, 50, 60, 255, 70, 80, 90, 255, 100, 110, 120, 255];
        let empty_mask = vec![0u8; 4];
        assert_eq!(inpaint_rgba(&rgba, &empty_mask, 2, 2, 3, false), rgba);

        let full_mask = vec![255u8; 4];
        let full_out = inpaint_rgba(&rgba, &full_mask, 2, 2, 3, true);
        assert_eq!(full_out.len(), rgba.len());

        let one_mask = vec![0u8, 255, 0, 0];
        let zero_rad = inpaint_rgba(&rgba, &one_mask, 2, 2, 0, false);
        assert_eq!(zero_rad.len(), rgba.len());
        assert_eq!(&zero_rad[0..4], &rgba[0..4]);
    }
}
