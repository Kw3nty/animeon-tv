package cc.animeon.tv.data

/** Same signature as the app's ApiException in data/Net.kt (Net itself needs Android / OkHttp). */
class ApiException(val code: Int, msg: String, val body: String = "", val retryAfter: Long = 0) : Exception(msg)
