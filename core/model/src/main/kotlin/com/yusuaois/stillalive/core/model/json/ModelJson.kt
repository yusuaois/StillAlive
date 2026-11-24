package com.yusuaois.stillalive.core.model.json

import kotlinx.serialization.json.Json

val ModelJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
    explicitNulls = false
    classDiscriminator = "type"
}
