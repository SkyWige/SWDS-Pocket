package ru.skywige.swds

internal object PocketRules {
    fun inQuiet(now:Int,start:Int,end:Int):Boolean {
        if(now !in 0..1439 || start !in 0..1439 || end !in 0..1439 || start==end)return false
        return if(start<end)now in start until end else now>=start || now<end
    }
    fun delivery(level:String,silent:Boolean,quiet:Boolean,sourceMode:String):String=when{
        level=="critical" -> if(silent)"silent" else "normal"
        sourceMode=="archive" -> "archive"
        silent || quiet || sourceMode=="silent" -> "silent"
        else -> "normal"
    }
    fun channelKey(source:String)=source.trim().ifEmpty{"SWDS"}.take(60)
    fun progress(value:Int)=if(value in 0..100)value else -1
}
