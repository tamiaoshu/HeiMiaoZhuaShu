package local.wearshifter.core

/** 串口建立后等待首个可靠HELLO确认；使用独立握手期限。 */
class DedicatedHandshake(private val timeoutMillis:Long=InputTuning.DEDICATED_HANDSHAKE_MILLIS) {
    private var started:Long?=null
    var ready=false;private set
    val waiting get()=started!=null&&!ready
    fun begin(now:Long):Boolean {if(started!=null||ready)return false;started=now;return true}
    fun acknowledge():Boolean {if(!waiting)return false;ready=true;started=null;return true}
    fun remainingMillis(now:Long)=started?.let{(timeoutMillis-(now-it).coerceAtLeast(0)).coerceAtLeast(0)}?:0L
    fun reset(){started=null;ready=false}
}
