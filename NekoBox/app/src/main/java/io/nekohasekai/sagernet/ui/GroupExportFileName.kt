package io.nekohasekai.sagernet.ui

internal fun groupExportFileName(groupName: String, extension: String): String = buildString {
    for (character in groupName) {
        append(if (character == '/' || character == '\\' || character.isISOControl()) '_' else character)
    }
    append('.')
    append(extension)
}
