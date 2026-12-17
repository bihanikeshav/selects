package app.selects.mobile.util

/** "1.2 GB", "340 MB", "80 KB". */
fun formatBytes(bytes: Long): String =
    when {
        bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576 -> "%.0f MB".format(bytes / 1_048_576.0)
        else -> "${bytes / 1024} KB"
    }
