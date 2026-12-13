package ru.skywige.swds

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File

/** Only a thumbnail of an explicitly selected local photo. Never sent to SWDS. */
internal object WidgetPhoto {
    fun file(ctx:Context,id:Int)=File(ctx.noBackupFilesDir,"frame-$id.jpg")

    fun save(ctx:Context,id:Int,uri:Uri){
        require(uri.scheme=="content")
        val provider=ctx.contentResolver
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        provider.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,bounds) }
        val longest=maxOf(bounds.outWidth,bounds.outHeight)
        require(bounds.outWidth>0 && bounds.outHeight>0 && longest<=50000)
        val opts=BitmapFactory.Options()
        while(longest/opts.inSampleSize.coerceAtLeast(1)>900)opts.inSampleSize=opts.inSampleSize.coerceAtLeast(1)*2
        val raw=provider.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) }?:error("Формат фото не поддерживается")
        val orientation=runCatching { provider.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)
        }}.getOrNull()
        val m=Matrix()
        when(orientation){
            2->m.setScale(-1f,1f)
            3->m.setRotate(180f)
            4->m.setScale(1f,-1f)
            5->{m.setRotate(90f);m.postScale(-1f,1f)}
            6->m.setRotate(90f)
            7->{m.setRotate(-90f);m.postScale(-1f,1f)}
            8->m.setRotate(-90f)
        }
        val scale=minOf(1f,420f/maxOf(raw.width,raw.height))
        m.postScale(scale,scale)
        val thumb=Bitmap.createBitmap(raw,0,0,raw.width,raw.height,m,true)
        val temp=File.createTempFile("photo",".part",ctx.noBackupFilesDir)
        try{
            temp.outputStream().use{check(thumb.compress(Bitmap.CompressFormat.JPEG,90,it))}
            check(temp.renameTo(file(ctx,id)))
        }finally{temp.delete()}
    }
}
