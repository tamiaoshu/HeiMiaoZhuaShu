package local.wearshifter.androidmouse

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.*
import local.wearshifter.core.*
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal data class PhotoObservation(val image:Bitmap,val text:String,val layout:Boolean,val vector:ByteArray)

/** 每次拍摄/批量导入共用同一解释器，结束后释放。输入图像不离开手机。 */
internal class RemoteEncoder(context:Context):AutoCloseable {
    private val engine=context.assets.open("infrared/vision/mobilenet_v3_small.tflite").use { input ->
        val bytes=input.readBytes()
        val model=ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        model.put(bytes).rewind()
        Interpreter(model,Interpreter.Options().setNumThreads(2))
    }

    fun encode(image:Bitmap):ByteArray {
        val count=224*224
        val pixels=IntArray(count)
        Bitmap.createScaledBitmap(image,224,224,true).getPixels(pixels,0,224,0,0,224,224)
        val buffer=ByteBuffer.allocateDirect(count*12).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            buffer.putFloat(((p shr 16) and 255)/255f)
            buffer.putFloat(((p shr 8) and 255)/255f)
            buffer.putFloat((p and 255)/255f)
        }
        buffer.rewind()
        val result=arrayOf(FloatArray(RemoteSample.size))
        engine.run(buffer,result)
        return RemoteSample.quantize(result[0])
    }
    override fun close() = engine.close()
}

internal class SampleBook(context:Context) {
    private val assets=context.assets
    private val folder=File(context.filesDir,"remote-samples")
    private fun safe(name:String)=name.matches(Regex("[0-9a-f]{32}\\.jpg"))

    suspend fun read(profiles:List<IrProfile>):RemoteGallery=withContext(Dispatchers.IO) {
        val personal=folder.listFiles().orEmpty().filter { it.name.endsWith(".json") }
            .sortedByDescending { it.lastModified() }.mapNotNull { meta ->
                runCatching {
                    val obj=JSONObject(meta.readText())
                    val file=meta.nameWithoutExtension+".jpg"
                    require(safe(file) && File(folder,file).isFile)
                    val vector=android.util.Base64.decode(obj.getString("vector"),android.util.Base64.NO_WRAP)
                    require(vector.size==RemoteSample.size)
                    RemoteSample(file,obj.getString("type"),obj.getString("brand"),obj.getString("model"),
                        obj.optString("profile"),vector,true,obj.optString("suggestion"))
                }.getOrNull()
            }
        val vectors=assets.open("infrared/vision/embeddings.bin").use { it.readBytes() }
        val samples=assets.open("infrared/vision/references.tsv").bufferedReader().useLines { RemoteSample.catalog(it,vectors) }
        RemoteGallery(profiles,personal+samples)
    }

    fun thumbnail(sample:RemoteSample):Bitmap? {
        fun open():InputStream=if(sample.personal && safe(sample.file)) File(folder,sample.file).inputStream()
            else assets.open("infrared/samples/"+sample.file)
        return runCatching {
            val opt=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            open().use { BitmapFactory.decodeStream(it,null,opt) }
            opt.inJustDecodeBounds=false
            opt.inSampleSize=1
            while(maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize>680) opt.inSampleSize*=2
            open().use { BitmapFactory.decodeStream(it,null,opt) }
        }.getOrNull()
    }

    /** 以照片的模型向量去重。批量收录只存参考，确认试键后才记住码表。 */
    fun keep(o:PhotoObservation,type:String,brand:String,model:String,profile:String="",suggestion:String=""):Boolean {
        folder.mkdirs()
        val hash=MessageDigest.getInstance("SHA-256").digest(o.vector).take(16).joinToString("") { "%02x".format(it) }
        val photo=File(folder,"$hash.jpg")
        val meta=File(folder,"$hash.json")
        if(meta.isFile && profile.isBlank()) return false
        val data=JSONObject().put("type",type).put("brand",brand).put("model",model).put("profile",profile)
            .put("suggestion",suggestion).put("vector",android.util.Base64.encodeToString(o.vector,android.util.Base64.NO_WRAP))
        if(!photo.exists()) {
            val scale=maxOf(o.image.width,o.image.height)/600f
            val small=if(scale<=1) o.image else Bitmap.createScaledBitmap(o.image,(o.image.width/scale).toInt().coerceAtLeast(1),
                (o.image.height/scale).toInt().coerceAtLeast(1),true)
            val tmp=File(folder,"$hash.image")
            tmp.outputStream().use { check(small.compress(Bitmap.CompressFormat.JPEG,90,it)) }
            check(tmp.renameTo(photo))
        }
        val tmp=File(folder,"$hash.meta")
        tmp.writeText(data.toString())
        check(tmp.renameTo(meta))
        return true
    }

    fun forget(file:String) {
        if(!safe(file)) return
        File(folder,file.removeSuffix(".jpg")+".json").delete()
        File(folder,file).delete()
    }

    fun link(file:String,profile:IrProfile) {
        if(!safe(file)) return
        val f=File(folder,file.removeSuffix(".jpg")+".json")
        if(!f.isFile) return
        val data=JSONObject(f.readText()).put("type",profile.type).put("brand",profile.brand).put("profile",profile.id)
        data.remove("suggestion")
        val tmp=File(folder,file+".tmp")
        tmp.writeText(data.toString())
        check(tmp.renameTo(f))
    }
}
