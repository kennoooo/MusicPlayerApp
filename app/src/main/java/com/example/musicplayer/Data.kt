package com.example.musicplayer

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.first

@Entity(indices = [androidx.room.Index(value = ["login"], unique = true)])
data class User(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val login: String,
    val passwordHash: String,
    val salt: String
)

@Entity
data class Content(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val year: Int,
    val description: String,
    val rating: Int,
    val url: String,
    val duration: Long,
    val addedAt: Long,
    val cover: String?,
    val lyrics: String?
)

@Entity(primaryKeys = ["userId", "contentId"])
data class UserContent(
    val userId: Int,
    val contentId: Int,
    val favorite: Boolean = false,
    val progress: Long = 0,
    val bookmark: Long = 0
)

@Entity
data class Downloads(
    @PrimaryKey val contentId: Int,
    val path: String,
    val status: String
)

@Entity
data class Playlist(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val userId: Int,
    val name: String
)

@Entity
data class PlaylistItem(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val playlistId: Int,
    val contentId: Int,
    val position: Int
)

@Entity
data class PlayEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Int,
    val contentId: Int,
    val time: Long,
    val listened: Long
)

data class Track(@Embedded val info: Content, val path: String) {
    val id get() = info.id
}

@Dao
interface AppDao {
    @Insert suspend fun addUser(user: User): Long
    @Query("SELECT * FROM User WHERE login = :login") suspend fun findUser(login: String): User?
    @Query("SELECT * FROM User WHERE id = :id") suspend fun user(id: Int): User?

    @Insert suspend fun addContent(content: Content): Long
    @Update suspend fun updateContent(content: Content)
    @Insert suspend fun addDownload(download: Downloads)
    @Query("SELECT Content.*, Downloads.path AS path FROM Content INNER JOIN Downloads ON Downloads.contentId = Content.id WHERE Downloads.status = 'готово' ORDER BY Content.title")
    suspend fun tracks(): List<Track>

    @Query("DELETE FROM Content WHERE id = :id") suspend fun deleteContent(id: Int)
    @Query("DELETE FROM Downloads WHERE contentId = :id") suspend fun deleteDownload(id: Int)
    @Query("DELETE FROM UserContent WHERE contentId = :id") suspend fun deleteUserContent(id: Int)
    @Query("DELETE FROM PlaylistItem WHERE contentId = :id") suspend fun deleteFromPlaylists(id: Int)
    @Query("DELETE FROM PlayEvent WHERE contentId = :id") suspend fun deleteEvents(id: Int)

    @Query("SELECT * FROM UserContent WHERE userId = :userId") suspend fun userContent(userId: Int): List<UserContent>
    @Query("SELECT * FROM UserContent WHERE userId = :userId AND contentId = :contentId") suspend fun userContentOne(userId: Int, contentId: Int): UserContent?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveUserContent(item: UserContent)

    @Insert suspend fun addPlaylist(playlist: Playlist): Long
    @Update suspend fun updatePlaylist(playlist: Playlist)
    @Query("SELECT * FROM Playlist WHERE userId = :userId ORDER BY name") suspend fun playlists(userId: Int): List<Playlist>
    @Query("DELETE FROM Playlist WHERE id = :id") suspend fun deletePlaylist(id: Int)
    @Query("DELETE FROM PlaylistItem WHERE playlistId = :id") suspend fun clearPlaylist(id: Int)
    @Query("SELECT * FROM PlaylistItem WHERE playlistId = :id ORDER BY position") suspend fun items(id: Int): List<PlaylistItem>
    @Insert suspend fun addItem(item: PlaylistItem)
    @Update suspend fun updateItem(item: PlaylistItem)
    @Query("DELETE FROM PlaylistItem WHERE id = :id") suspend fun deleteItem(id: Int)

    @Insert suspend fun addEvent(event: PlayEvent): Long
    @Query("UPDATE PlayEvent SET listened = :listened WHERE id = :id") suspend fun setListened(id: Long, listened: Long)
    @Query("SELECT * FROM PlayEvent WHERE userId = :userId AND time >= :since ORDER BY time DESC") suspend fun events(userId: Int, since: Long): List<PlayEvent>
}

@Database(
    entities = [User::class, Content::class, UserContent::class, Downloads::class, Playlist::class, PlaylistItem::class, PlayEvent::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao
}

object Db {
    private var instance: AppDatabase? = null

    fun dao(context: Context): AppDao {
        val db = instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "player.db").build()
        instance = db
        return db.dao()
    }
}

val Context.dataStore by preferencesDataStore(name = "settings")

object Keys {
    val user = intPreferencesKey("user")
    val theme = stringPreferencesKey("theme")
    val accent = stringPreferencesKey("accent")
    val textSize = stringPreferencesKey("textSize")
    val compact = stringPreferencesKey("compact")
    val covers = stringPreferencesKey("covers")
    val sections = stringPreferencesKey("sections")
    fun city(user: Int) = stringPreferencesKey("city$user")
    fun avatar(user: Int) = stringPreferencesKey("avatar$user")
    fun follows(user: Int) = stringPreferencesKey("follows$user")
}

suspend fun Context.prefs(): Preferences = dataStore.data.first()

suspend fun <T> Context.save(key: Preferences.Key<T>, value: T) {
    dataStore.edit { it[key] = value }
}
