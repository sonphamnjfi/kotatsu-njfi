package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Wraps non-[IOException] failures from downstream interceptors into [IOException]
 * so OkHttp async calls do not terminate worker threads with uncaught exceptions.
 */
class UncaughtExceptionInterceptor : Interceptor {

	override fun intercept(chain: Interceptor.Chain): Response {
		return try {
			chain.proceed(chain.request())
		} catch (e: IOException) {
			throw e
		} catch (e: VirtualMachineError) {
			throw e
		} catch (e: Throwable) {
			throw IOException(e.message ?: e.javaClass.simpleName, e)
		}
	}
}
