package cc.kafuu.bilidownload.common.model

/** 任务入队时确定的两级目录名，供应用文件、公共存储和 SAF 导出共同使用。 */
data class EpisodeDirectory(
    val seasonName: String,
    val episodeName: String,
) {
    val segments: List<String>
        get() = listOf(seasonName, episodeName)
}
