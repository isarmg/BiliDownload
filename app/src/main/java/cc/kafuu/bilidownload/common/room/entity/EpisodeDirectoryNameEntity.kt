package cc.kafuu.bilidownload.common.room.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 首次按 B 站标识分配的目录名。分集改名和删除下载任务后，后续下载仍使用原有目录。 */
@Entity(tableName = "EpisodeDirectoryName")
data class EpisodeDirectoryNameEntity(
    @PrimaryKey val biliKey: String,
    val name: String,
)
