package com.localgallery.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [MediaEntity::class], version = 1, exportSchema = true)
@TypeConverters(MediaConverters::class)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao

    companion object {
        fun create(context: Context): GalleryDatabase =
            Room.databaseBuilder(context.applicationContext, GalleryDatabase::class.java, "gallery.db").build()
    }
}
