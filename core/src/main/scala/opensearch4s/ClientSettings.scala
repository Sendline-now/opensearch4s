package opensearch4s

import java.net.URI
import javax.net.ssl.SSLContext
import java.util.concurrent.TimeUnit

import scala.util.Try
import scala.concurrent.duration.FiniteDuration

import opensearch4s.http.{Authentication, RetryPolicy}

final class ClientSettings private (
    val nodes: Vector[URI],
    val authentication: Authentication,
    val requestTimeout: FiniteDuration,
    val connectTimeout: FiniteDuration,
    val retryPolicy: RetryPolicy,
    val sslContext: Option[SSLContext],
    val maxBulkBytes: Int,
    val maxConcurrentRequests: Int,
    val nodeRest: FiniteDuration,
):
  def withAuthentication(value: Authentication): ClientSettings     = copy(authentication = value)
  def withBasicAuth(user: String, password: String): ClientSettings = withAuthentication(Authentication.basic(user, password))
  def withRequestTimeout(value: FiniteDuration): ClientSettings     = copy(requestTimeout = value)
  def withConnectTimeout(value: FiniteDuration): ClientSettings     = copy(connectTimeout = value)
  def withRetryPolicy(value: RetryPolicy): ClientSettings           = copy(retryPolicy = value)
  def withSslContext(value: SSLContext): ClientSettings             = copy(sslContext = Some(value))

  def withMaxBulkBytes(value: Int): ClientSettings =
    require(value > 0, s"a bulk request holds at least one byte: $value")
    copy(maxBulkBytes = value)

  def withMaxConcurrentRequests(value: Int): ClientSettings =
    require(value > 0, s"a client sends at least one request at a time: $value")
    copy(maxConcurrentRequests = value)

  def withNodeRest(value: FiniteDuration): ClientSettings = copy(nodeRest = value)

  override def toString: String = s"ClientSettings(${nodes.mkString(", ")})"

  private def copy(
      authentication: Authentication = authentication,
      requestTimeout: FiniteDuration = requestTimeout,
      connectTimeout: FiniteDuration = connectTimeout,
      retryPolicy: RetryPolicy = retryPolicy,
      sslContext: Option[SSLContext] = sslContext,
      maxBulkBytes: Int = maxBulkBytes,
      maxConcurrentRequests: Int = maxConcurrentRequests,
      nodeRest: FiniteDuration = nodeRest,
  ): ClientSettings =
    new ClientSettings(nodes, authentication, requestTimeout, connectTimeout, retryPolicy, sslContext, maxBulkBytes, maxConcurrentRequests, nodeRest)

object ClientSettings:
  private val DefaultMaxBulkBytes          = 8 * 1024 * 1024
  private val DefaultMaxConcurrentRequests = 100

  def of(first: String, rest: String*): ClientSettings =
    new ClientSettings(
      nodes = (first +: rest.toVector).map(nodeOf),
      authentication = Authentication.None,
      requestTimeout = FiniteDuration(30, TimeUnit.SECONDS),
      connectTimeout = FiniteDuration(5, TimeUnit.SECONDS),
      retryPolicy = RetryPolicy.Default,
      sslContext = None,
      maxBulkBytes = DefaultMaxBulkBytes,
      maxConcurrentRequests = DefaultMaxConcurrentRequests,
      nodeRest = FiniteDuration(30, TimeUnit.SECONDS),
    )

  private def nodeOf(address: String): URI =
    require(!address.contains('@'), "credentials do not belong in a node address; pass them with withBasicAuth")

    Try(URI.create(address.stripSuffix("/"))).toOption
      .filter(uri => uri.getHost != null && Set("http", "https").contains(uri.getScheme))
      .getOrElse(throw IllegalArgumentException(s"a node address looks like https://search-1:9200, not '$address'"))
  end nodeOf
