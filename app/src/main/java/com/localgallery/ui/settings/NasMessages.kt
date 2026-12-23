package com.localgallery.ui.settings

import com.localgallery.data.remote.NasError
import com.localgallery.data.remote.userMessage

/** Plain-language text for each way a NAS call can fail. */
fun describe(error: NasError): String = error.userMessage()
