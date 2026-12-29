package com.nuvio.tv.data.remote.dto

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import com.squareup.moshi.Moshi
import java.lang.reflect.Type

object AddonBehaviorHintsAdapterFactory : JsonAdapter.Factory {
    override fun create(type: Type, annotations: Set<Annotation>, moshi: Moshi): JsonAdapter<*>? {
        if (type != AddonBehaviorHintsDto::class.java || annotations.isNotEmpty()) return null
        val delegate = moshi.nextAdapter<AddonBehaviorHintsDto>(this, type, annotations)
        return object : JsonAdapter<AddonBehaviorHintsDto>() {
            override fun fromJson(reader: JsonReader): AddonBehaviorHintsDto? {
                if (reader.peek() == JsonReader.Token.BEGIN_OBJECT) return delegate.fromJson(reader)
                reader.skipValue()
                return null
            }

            override fun toJson(writer: JsonWriter, value: AddonBehaviorHintsDto?) = delegate.toJson(writer, value)
        }
    }
}
