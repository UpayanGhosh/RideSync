package app.ridesync.core

import java.util.Calendar

/** Control payloads observed for K1G projection. Values remain subject to hardware validation. */
object DashboardMessages {
    private fun s(t:Int, sub:Int, vararg v:Int) = Segment(t, sub, v.map(Int::toByte).toByteArray())
    private fun text(t:Int, sub:Int, value:String, limit:Int) = Segment(t,sub,value.toByteArray(Charsets.UTF_8).take(limit).toByteArray()+byteArrayOf(0))
    data class NavFields(val title:String="", val glyph:Int=255, val turnUnit:Int=0x30, val totalDist:Int=0, val totalUnit:Int=0x10, val eta:String="0000", val turnDist:Int=0)
    fun time():List<Segment> { val c=Calendar.getInstance(); return listOf(s(6,6,c.get(Calendar.HOUR_OF_DAY),c.get(Calendar.MINUTE),c.get(Calendar.SECOND))) }
    fun startBurst(name:String):List<List<Segment>> = listOf(listOf(s(8,4,1)),listOf(text(6,11,name,200)),time(),listOf(s(5,0x57,0x55)),listOf(s(5,0x56,0xaa)),listOf(s(6,5,0xaa)),listOf(s(5,0x17,0xaa)),listOf(s(10,2,0xaa,0x55,0,0,0,0,0,0)),listOf(s(6,8,255),s(6,3,0x55),s(6,4,0xa2),s(6,15,0xaa),s(6,1,1),s(5,0x4c,0x13),s(5,0x2d,0,0),s(5,0x1b,0x19),s(5,0x21,0x32),s(5,0x4d,0x32)))
    fun navContext()=listOf(s(5,0x2e,0x1e))
    fun emptyLists()=(0x2f..0x33).map { s(5,it,0) }
    fun navPlaceholder()=listOf(s(6,10,0,0))
    fun navStart()=listOf(s(6,0x80,0x0b))
    fun projectionFrame()=listOf(s(5,0x56,0x55))
    fun projectionStop()=listOf(s(5,0x56,0xaa))
    fun projectionOff()=listOf(s(6,5,0xaa))
    fun ackKeyframe()=listOf(s(6,0x11,0x55))
    fun ackFrame()=listOf(s(6,0x12,0x55))
    fun buttonAck(code:Int)=listOf(s(6,0x80,code))
    fun routeCard(f:NavFields,on:Boolean):List<Segment> = listOf(text(5,1,f.title,60),s(5,2,f.glyph),s(5,3,255),s(5,5,0,0),s(5,6,f.turnUnit),s(5,7,0x30),Segment(5,8,(if(f.eta.matches(Regex("[0-9]{4}"))) f.eta else "0000").toByteArray()),s(5,0x54,0x30),s(5,9,(f.totalDist.coerceIn(0,65535) shr 8),f.totalDist.coerceIn(0,65535)),s(5,0x46,f.totalUnit),s(5,10,0x55),s(5,12,4),Segment(5,11,"001000".toByteArray()),s(5,0x55,0x20),s(6,5,if(on) 0x55 else 0xaa),s(6,13,0xaa))
    fun activeNav(f:NavFields):List<Segment> {
        val turn=f.turnDist.coerceIn(0,65535); val total=f.totalDist.coerceIn(0,65535)
        return listOf(s(5,2,f.glyph),s(5,4,turn shr 8,turn),s(5,6,f.turnUnit),s(5,3,255),s(5,5,0,0),s(5,7,0x30),s(5,9,total shr 8,total),s(5,0x46,f.totalUnit),s(5,10,0x55),s(6,5,0x55),s(6,13,0xaa))
    }
    fun heartbeat(batteryPct:Int,charging:Boolean,signal:Boolean,gpsFix:Boolean,tempC:Int,headingDeg:Int):List<Segment> { val d=((headingDeg%360)+360)%360; return listOf(s(6,8,5),s(6,16,(tempC+40).coerceIn(0,255)),s(6,3,if(gpsFix) 0x55 else 0xaa),s(6,4,batteryPct.coerceIn(0,100)+100),s(6,15,if(charging) 0x55 else 0xaa),s(6,1,if(signal) 1 else 0),s(5,0x4c,0x13),s(5,0x2d,d shr 8,d),s(5,0x1b,0x19),s(5,0x21,0x32),s(5,0x4d,0x32)) }
    fun callNotify(caller:String)=listOf(text(5,0x22,caller,20))
    fun callClear()=listOf(s(5,0x22,0))
    fun musicActive(on:Boolean)=listOf(s(5,0x17,if(on) 0x55 else 0xaa))
    fun musicPlaying(on:Boolean)=listOf(s(5,0x19,if(on) 0x55 else 0xaa))
    private fun field(v:String) = v.take(19).map { it.code.coerceAtMost(255).toByte() }.toByteArray()
    fun nowPlaying(title:String,album:String,artist:String):List<Segment> = listOf(Segment(5,13,field(title)+byteArrayOf(0)+field(album)+byteArrayOf(0)+field(artist)))
}
