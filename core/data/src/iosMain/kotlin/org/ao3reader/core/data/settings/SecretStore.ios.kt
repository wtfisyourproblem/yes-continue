@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package org.ao3reader.core.data.settings

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.ao3reader.core.data.platform.PlatformContext
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal object IosKeychain {
    fun save(service: String, account: String, value: String) {
        delete(service, account)
        val bytes = value.encodeToByteArray()
        val data = bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
        }
        val query = CFDictionaryCreateMutable(kCFAllocatorDefault, 0, null, null) ?: return
        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)
        val cfData = CFBridgingRetain(data)
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, cfService)
            CFDictionaryAddValue(query, kSecAttrAccount, cfAccount)
            CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            CFDictionaryAddValue(query, kSecValueData, cfData)
            SecItemAdd(query, null)
        } finally {
            if (cfService != null) CFRelease(cfService)
            if (cfAccount != null) CFRelease(cfAccount)
            if (cfData != null) CFRelease(cfData)
            CFRelease(query)
        }
    }

    fun load(service: String, account: String): String? = memScoped {
        val query = CFDictionaryCreateMutable(kCFAllocatorDefault, 0, null, null) ?: return null
        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)
        val result = alloc<CFTypeRefVar>()
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, cfService)
            CFDictionaryAddValue(query, kSecAttrAccount, cfAccount)
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
            val status = SecItemCopyMatching(query, result.ptr)
            if (status != errSecSuccess) return null
            val nsData = CFBridgingRelease(result.value) as? NSData ?: return null
            NSString.create(data = nsData, encoding = NSUTF8StringEncoding)?.toString()
        } finally {
            if (cfService != null) CFRelease(cfService)
            if (cfAccount != null) CFRelease(cfAccount)
            CFRelease(query)
        }
    }

    fun delete(service: String, account: String) {
        val query = CFDictionaryCreateMutable(kCFAllocatorDefault, 0, null, null) ?: return
        val cfService = CFBridgingRetain(service)
        val cfAccount = CFBridgingRetain(account)
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, cfService)
            CFDictionaryAddValue(query, kSecAttrAccount, cfAccount)
            SecItemDelete(query)
        } finally {
            if (cfService != null) CFRelease(cfService)
            if (cfAccount != null) CFRelease(cfAccount)
            CFRelease(query)
        }
    }
}

internal actual object SecretStore {
    actual val AI_KEY: String = "translation_ai_key"
    private const val SERVICE = "org.ao3reader.ios.secrets"

    actual fun save(context: PlatformContext, name: String, value: String) {
        IosKeychain.save(SERVICE, name, value)
    }

    actual fun load(context: PlatformContext, name: String): String =
        IosKeychain.load(SERVICE, name).orEmpty()

    actual fun clear(context: PlatformContext, name: String) {
        IosKeychain.delete(SERVICE, name)
    }
}
