package com.localgallery.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [MediaEntity::class], version = 2, exportSchema = true)
@TypeConverters(MediaConverters::class)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        fun create(context: Context): GalleryDatabase =
            Room.databaseBuilder(context.applicationContext, GalleryDatabase::class.java, "gallery.db")
                .addMigrations(MIGRATION_1_2)
                .build()

        /** Adds [MediaEntity.userDeleted]. Existing rows were not deleted in the app, so they start false. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE media ADD COLUMN userDeleted INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
