package app.mbrowser.data

fun MBrowserRepository.saveOpdsCredentials(
    profileId: String,
    catalogId: String,
    username: String,
    password: String,
) {
    putOpdsField("opds_user_${profileId}_$catalogId", username)
    putOpdsField("opds_pass_${profileId}_$catalogId", password)
}

fun MBrowserRepository.loadOpdsCredentials(profileId: String, catalogId: String): Pair<String, String>? {
    val user = runCatching { vault.get("opds_user_${profileId}_$catalogId") }.getOrNull().orEmpty()
    val pass = runCatching { vault.get("opds_pass_${profileId}_$catalogId") }.getOrNull().orEmpty()
    return if (user.isBlank() && pass.isBlank()) null else user to pass
}

fun MBrowserRepository.removeOpdsCredentials(profileId: String, catalogId: String) {
    vault.remove("opds_user_${profileId}_$catalogId")
    vault.remove("opds_pass_${profileId}_$catalogId")
}

private fun MBrowserRepository.putOpdsField(key: String, value: String) {
    if (value.isNotBlank()) vault.put(key, value) else vault.remove(key)
}
