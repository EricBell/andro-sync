package com.localgallery.data.remote

/** Plain-language text for each way a NAS call can fail; shown in Settings and in the sync status. */
fun NasError.userMessage(): String = when (val error = this) {
    is NasError.Unreachable ->
        "Couldn't reach the NAS. Check the address and port, and that you're on your home network."
    NasError.Timeout ->
        "The NAS didn't answer in time. Check that you're on your home network and the address is right."
    is NasError.Unauthorized -> if (error.httpCode == 403) {
        "This user isn't allowed to use WebDAV on that folder. Check the user's permissions on the NAS."
    } else {
        "The NAS rejected the user name or password."
    }
    NasError.NotFound ->
        "That folder wasn't found on the NAS. Check the folder name at the end of the address."
    is NasError.UntrustedCertificate -> if (error.pinChanged) {
        "The NAS's certificate has changed since you trusted it. If you didn't change it on the NAS, don't continue."
    } else {
        "The NAS uses a security certificate this device doesn't know yet."
    }
    NasError.CleartextNotAllowed ->
        "That address uses plain http://, which sends your password unencrypted. Use https://, " +
            "or turn on \"Allow unencrypted connection\" below."
    NasError.InsufficientStorage ->
        "The NAS is out of storage space. Free up space on the NAS, then sync again."
    is NasError.Other -> error.message
}
