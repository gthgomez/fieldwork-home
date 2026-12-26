package app.lawnchair.data.folder.service

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import app.lawnchair.data.folder.FolderInfoEntity
import app.lawnchair.data.folder.FolderItemEntity

@Entity(tableName = "LayoutJournal")
data class JournalRow(@PrimaryKey val id: Int = 1, val payload: String)

@Dao
interface RevisionDao {
    @Query("SELECT * FROM Folders ORDER BY id")
    fun groups(): List<FolderInfoEntity>

    @Query("SELECT * FROM FolderItems ORDER BY id")
    fun members(): List<FolderItemEntity>

    @Query("SELECT payload FROM LayoutJournal WHERE id = 1")
    fun history(): String?

    @Upsert
    fun save(row: JournalRow)

    @Insert
    fun add(group: FolderInfoEntity)

    @Update
    fun change(group: FolderInfoEntity): Int

    @Insert
    fun add(member: FolderItemEntity)

    @Query("DELETE FROM FolderItems WHERE id = :id")
    fun removeMember(id: Int): Int

    @Query("DELETE FROM Folders WHERE id = :id AND NOT EXISTS (SELECT 1 FROM FolderItems WHERE folderId = :id)")
    fun removeEmpty(id: Int): Int
}
