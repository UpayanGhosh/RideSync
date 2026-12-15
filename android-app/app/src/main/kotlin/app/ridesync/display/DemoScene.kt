package app.ridesync.display

import android.graphics.*
import android.os.Handler
import android.os.Looper
import app.ridesync.navigation.FrameSource
import kotlin.math.sin

/** Deliberately schematic, visibly simulated scene; never presented as Google map data. */
class DemoScene : FrameSource {
    private val handler=Handler(Looper.getMainLooper())
    private val bitmap=Bitmap.createBitmap(526,300,Bitmap.Config.ARGB_8888)
    private val canvas=Canvas(bitmap)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var step=0L
    private var callback: ((Bitmap)->Unit)?=null
    private val tick=object:Runnable {
        override fun run() {
            canvas.drawColor(Color.rgb(15,23,29))
            paint.color=Color.rgb(35,47,55);paint.strokeWidth=12f;paint.style=Paint.Style.STROKE
            for (i in 0..6) {
                val x=i*100f-50+(step%100).toFloat()/4
                canvas.drawLine(x,0f,x+140,300f,paint)
                canvas.drawLine(0f,i*65f-30,526f,i*65f+10,paint)
            }
            val path=Path().apply { moveTo(263f,300f);lineTo(263f,180f);quadTo(263f,140f,305f,140f);lineTo(400f,140f);lineTo(400f,70f) }
            paint.strokeWidth=22f;paint.color=Color.rgb(16,54,66);canvas.drawPath(path,paint)
            paint.strokeWidth=8f;paint.color=Color.rgb(114,213,230);canvas.drawPath(path,paint)
            paint.style=Paint.Style.FILL
            paint.color=Color.WHITE
            canvas.drawPath(Path().apply { moveTo(263f,190f);lineTo(249f,220f);lineTo(263f,214f);lineTo(277f,220f);close() },paint)
            paint.color=Color.rgb(114,213,230);canvas.drawCircle(360f+sin(step/12.0).toFloat()*10,140f,6f,paint)
            paint.color=Color.rgb(15,23,29);canvas.drawRect(0f,0f,526f,61f,paint)
            paint.typeface=Typeface.create("sans-serif",Typeface.BOLD);paint.textSize=30f;paint.color=Color.WHITE
            canvas.drawText("↱  ${(300-step%240).toInt()} m",180f,34f,paint)
            paint.typeface=Typeface.DEFAULT;paint.textSize=15f;paint.color=Color.LTGRAY
            canvas.drawText("Test route · simulated",180f,54f,paint)
            paint.textSize=13f;paint.color=Color.rgb(114,213,230)
            canvas.drawText("DEMO · NOT GOOGLE MAPS",164f,282f,paint)
            step++;callback?.invoke(bitmap);handler.postDelayed(this,250)
        }
    }
    override fun start(onFrame:(Bitmap)->Unit,onFailure:(Throwable)->Unit) { callback=onFrame;handler.post(tick) }
    override fun close() { handler.removeCallbacks(tick);callback=null;bitmap.recycle() }
}
