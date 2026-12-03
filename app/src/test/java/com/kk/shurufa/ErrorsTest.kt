package com.kk.shurufa

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** No screen shows a class name or "Unable to resolve host": every failure is said in Chinese. */
class ErrorsTest {
    @Test fun ourOwnSentencesAreKept() {
        assertEquals("API Key 无效或没有权限", IllegalStateException("API Key 无效或没有权限").said("出错了"))
    }

    @Test fun theNetworkIsPutIntoWords() {
        assertEquals("连不上网络，检查一下网络或代理", UnknownHostException("Unable to resolve host \"api.example.com\"").said("出错了"))
        assertEquals("网络太慢，等了很久没有回应，再试一次", SocketTimeoutException("timeout").said("出错了"))
    }

    @Test fun aWrappedFailureIsReadByItsCause() {
        assertEquals("连不上网络，检查一下网络或代理", RuntimeException("java.net.UnknownHostException: x", UnknownHostException("x")).said("出错了"))
    }

    @Test fun whatCannotBeSaidBetterIsTheCallersOwnWords() {
        assertEquals("读不出这个备份文件", IOException("Unexpected end of stream").said("读不出这个备份文件"))
        assertEquals("出错了", IllegalArgumentException("Expected BEGIN_OBJECT").said("出错了"))
    }
}
