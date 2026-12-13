package app.mbrowser.data

fun MBrowserRepository.saveCloudSyncSecrets(
    profileId: String,
    bearerToken: String,
    passphrase: String,
) {
    putSyncSecret("sync_token_$profileId", bearerToken.trim())
    putSyncSecret("sync_pass_$profileId", passphrase)
}

fun MBrowserRepository.loadCloudSyncSecrets(profileId: String): Pair<String, String> {
    val token = runCatching { vault.get("sync_token_$profileId") }.getOrNull().orEmpty()
    val pass = runCatching { vault.get("sync_pass_$profileId") }.getOrNull().orEmpty()
    return token to pass
}

fun MBrowserRepository.clearCloudSyncSecrets(profileId: String) {
    vault.remove("sync_token_$profileId")
    vault.remove("sync_pass_$profileId")
}

private fun MBrowserRepository.putSyncSecret(key: String, value: String) {
    if (value.isNotEmpty()) vault.put(key, value) else vault.remove(key)
}
