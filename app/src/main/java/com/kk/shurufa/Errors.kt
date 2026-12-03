package com.kk.shurufa

import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * What went wrong, as a sentence a person can act on. Our own failures are written that way
 * already (they are in Chinese, like "API Key 无效或没有权限"); the platform's are put into words
 * here, so no screen shows "Unable to resolve host" or a class name. A failure wrapped in another
 * is read by its cause. [fallback] is said when nothing more useful is known.
 */
fun Throwable.said(fallback: String): String {
    val chain = generateSequence(this) { it.cause }.take(8).toList()
    chain.firstNotNullOfOrNull { t -> t.message?.takeIf { it.isWrittenForPeople() } }?.let { return it }
    for (t in chain) {
        when (t) {
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> return "连不上网络，检查一下网络或代理"
            is SocketTimeoutException -> return "网络太慢，等了很久没有回应，再试一次"
            is SSLException -> return "安全连接没建立起来：看看手机时间对不对，或者换个网络"
            is FileNotFoundException -> return "找不到这个文件"
            // a connection cut halfway; other I/O (a file) is said by the caller's [fallback]
            is SocketException -> return "网络中断了，再试一次"
            is OutOfMemoryError -> return "手机内存不够了，关掉几个应用再试"
            is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError -> return "这台手机上有个组件没能加载"
        }
    }
    return fallback
}

/** Our own messages are in Chinese; the platform's and libraries' are not. */
private fun String.isWrittenForPeople() = any { it in '\u4e00'..'\u9fff' }
