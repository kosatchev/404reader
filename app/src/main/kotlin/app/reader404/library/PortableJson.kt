package app.reader404.library

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterReader
import java.io.IOException
import java.io.Reader
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.FilterInputStream
import java.io.InputStream

/** Bound individual values, while documents, bookmarks and OCR pages stream independently. */
internal object PortableJson {
    const val NAME = ".404reader"
    const val VERSION = 1
    const val MAX_RECORD = 1_600_000
    const val MAX_FILE = 256L * 1024 * 1024
    class Input(input: InputStream): FilterInputStream(input) {
        private var size=0L
        override fun read(): Int = super.read().also {if(it>=0 && ++size>MAX_FILE) throw IOException("portable_limit")}
        override fun read(b: ByteArray,off: Int,len: Int): Int = super.read(b,off,len).also {
            if(it>0) {size+=it;if(size>MAX_FILE) throw IOException("portable_limit")}
        }
    }
    class Output(output: OutputStream): FilterOutputStream(output) {
        private var size=0L
        override fun write(b: Int) { if(++size>MAX_FILE) throw IOException("portable_limit");out.write(b) }
        override fun write(b: ByteArray,off: Int,len: Int) {
            size+=len;if(size>MAX_FILE) throw IOException("portable_limit");out.write(b,off,len)
        }
    }
    class Limited(input: Reader) : FilterReader(input) {
        private var remaining = MAX_RECORD + 4096
        private var total = 0L
        fun record() { remaining = MAX_RECORD + 4096 }
        override fun read(buffer: CharArray, off: Int, len: Int): Int {
            if (remaining <= 0 || total >= MAX_FILE) throw IOException("portable_limit")
            val n = super.read(buffer,off,minOf(len,remaining))
            if(n>0) {remaining-=n;total+=n}
            return n
        }
        override fun read(): Int { val b=CharArray(1); return if(read(b,0,1)<0) -1 else b[0].code }
    }
    fun value(reader: JsonReader, depth: Int = 0): Any {
        if(depth>24) throw IOException("portable_depth")
        return when(reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().also { out ->
                reader.beginObject();while(reader.hasNext()) out.put(reader.nextName(),value(reader,depth+1));reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().also { out ->
                reader.beginArray();while(reader.hasNext()) out.put(value(reader,depth+1));reader.endArray()
            }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NUMBER -> { val n=reader.nextString(); n.toLongOrNull() ?: n.toDouble().also { if(!it.isFinite()) throw IOException("portable_number") } }
            JsonToken.NULL -> { reader.nextNull();JSONObject.NULL }
            JsonToken.STRING -> reader.nextString()
            else -> throw IOException("portable_json")
        }
    }
    fun write(writer: JsonWriter, value: Any?) {
        when(value) {
            null,JSONObject.NULL -> writer.nullValue()
            is JSONObject -> {writer.beginObject();value.keys().forEach { writer.name(it);write(writer,value.get(it)) };writer.endObject()}
            is JSONArray -> {writer.beginArray();for(i in 0 until value.length()) write(writer,value.get(i));writer.endArray()}
            is Boolean -> writer.value(value)
            is Number -> writer.value(value)
            else -> writer.value(value.toString())
        }
    }
    fun name(value: String): String {
        if(value.isEmpty() || value=="." || value==".." || value.length>512 || value.any { it=='/' || it=='\\' || it=='\u0000' })
            throw IOException("portable_name")
        return value
    }
}
