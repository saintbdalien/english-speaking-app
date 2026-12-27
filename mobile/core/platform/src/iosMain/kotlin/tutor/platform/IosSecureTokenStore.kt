@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package tutor.platform

import kotlinx.cinterop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.CoreFoundation.*
import platform.Security.*

class IosSecureTokenStore : SecureTokenStore {
    // All values outlive this non-retaining dictionary. The returned CFData is owned by the caller.
    private inline fun <T> query(block: (CFMutableDictionaryRef) -> T): T {
        val service = checkNotNull(CFStringCreateWithCString(null, "app.engtutor.refresh.v1", kCFStringEncodingUTF8))
        try {
            val query = checkNotNull(CFDictionaryCreateMutable(null, 0, null, null))
            try {
                CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
                CFDictionarySetValue(query, kSecAttrService, service)
                return block(query)
            } finally {
                CFRelease(query)
            }
        } finally {
            CFRelease(service)
        }
    }

    override suspend fun load(): String? = withContext(Dispatchers.IO) {
        query { query ->
            CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
            memScoped {
                val result = alloc<CFTypeRefVar>()
                val status = SecItemCopyMatching(query, result.ptr)
                if (status == errSecItemNotFound) return@memScoped null
                check(status == errSecSuccess)
                val data: CFDataRef = checkNotNull(result.value).reinterpret()
                try {
                    val bytes = checkNotNull(CFDataGetBytePtr(data))
                    bytes.readBytes(CFDataGetLength(data).toInt()).decodeToString()
                } finally {
                    CFRelease(data)
                }
            }
        }
    }

    override suspend fun save(refreshToken: String) = withContext(Dispatchers.IO) {
        require(refreshToken.isNotBlank())
        val bytes = refreshToken.encodeToByteArray()
        val data = bytes.usePinned {
            checkNotNull(CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.toLong()))
        }
        try {
            query { query ->
                val values = checkNotNull(CFDictionaryCreateMutable(null, 0, null, null))
                try {
                    CFDictionarySetValue(values, kSecValueData, data)
                    CFDictionarySetValue(values, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                    val status = SecItemUpdate(query, values)
                    if (status == errSecItemNotFound) {
                        CFDictionarySetValue(query, kSecValueData, data)
                        CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                        check(SecItemAdd(query, null) == errSecSuccess)
                    } else {
                        check(status == errSecSuccess)
                    }
                } finally {
                    CFRelease(values)
                }
            }
        } finally {
            CFRelease(data)
        }
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        query { query ->
            val status = SecItemDelete(query)
            check(status == errSecSuccess || status == errSecItemNotFound)
        }
    }
}
