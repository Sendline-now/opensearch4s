package opensearch4s.http

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8

import scala.concurrent.duration.FiniteDuration

import com.github.plokhotnyuk.jsoniter_scala.core.JsonWriter

import opensearch4s.json.{JsonBytes, RawJson}

enum HttpMethod:
  case Get, Post, Put, Delete, Head

  def name: String = toString.toUpperCase

enum Repeat:
  case Never, WhenRefused, Always

final class HttpRequest private (
    val method: HttpMethod,
    val path: String,
    val params: Vector[(String, String)],
    val body: Array[Byte],
    val contentType: String,
    val headers: Vector[(String, String)],
    val repeat: Repeat,
    val timeout: Option[FiniteDuration],
    private[opensearch4s] val isUrgent: Boolean,
):
  def withParam(name: String, value: String): HttpRequest            = copy(params = params :+ (name, value))
  def withParams(added: Vector[(String, String)]): HttpRequest       = if added.isEmpty then this else copy(params = params ++ added)
  def withTimeout(value: Option[FiniteDuration]): HttpRequest        = if value.isEmpty then this else copy(timeout = value)
  def withBody(json: RawJson): HttpRequest                           = withBody(json.text.getBytes(UTF_8), HttpRequest.Json)
  def withBody(bytes: Array[Byte], contentType: String): HttpRequest = copy(body = bytes, contentType = contentType)

  def withHeader(name: String, value: String): HttpRequest = copy(headers = headers :+ (name, value))
  def withRepeat(value: Repeat): HttpRequest               = copy(repeat = value)

  private[opensearch4s] def urgent: HttpRequest = copy(isUrgent = true)

  private[opensearch4s] def writing(body: JsonWriter => Unit): HttpRequest = withBody(JsonBytes.writeWith(body), HttpRequest.Json)

  def bodyText: String = new String(body, UTF_8)

  def target: String =
    if params.isEmpty
    then path
    else params.map((name, value) => s"${HttpRequest.encode(name)}=${HttpRequest.encode(value)}").mkString(s"$path?", "&", "")

  override def toString: String = s"${method.name} $path"

  private def copy(
      params: Vector[(String, String)] = params,
      body: Array[Byte] = body,
      contentType: String = contentType,
      headers: Vector[(String, String)] = headers,
      repeat: Repeat = repeat,
      timeout: Option[FiniteDuration] = timeout,
      isUrgent: Boolean = isUrgent,
  ): HttpRequest = new HttpRequest(method, path, params, body, contentType, headers, repeat, timeout, isUrgent)

object HttpRequest:
  private[opensearch4s] val Json        = "application/json"
  private[opensearch4s] val NewlineJson = "application/x-ndjson"
  private val Empty: Array[Byte]        = Array.emptyByteArray

  private[opensearch4s] def isUnaddressable(segment: String): Boolean = segment.isEmpty || segment == "." || segment == ".."

  def apply(method: HttpMethod, segments: String*): HttpRequest =
    segments.foreach(segment => require(!isUnaddressable(segment), s"'$segment' cannot be a part of a path"))

    new HttpRequest(
      method = method,
      path = segments.map(encode).mkString("/", "/", ""),
      params = Vector.empty,
      body = Empty,
      contentType = Json,
      headers = Vector.empty,
      repeat = if method == HttpMethod.Get || method == HttpMethod.Head then Repeat.Always else Repeat.Never,
      timeout = None,
      isUrgent = false,
    )
  end apply

  def encode(text: String): String = URLEncoder.encode(text, UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

final class HttpResponse(val status: Int, val body: Array[Byte], val headers: Vector[(String, String)] = Vector.empty):
  def isSuccess: Boolean = status >= 200 && status < 300

  def text: String = new String(body, UTF_8)

  def header(name: String): Option[String] = headers.collectFirst { case (found, value) if found.equalsIgnoreCase(name) => value }
