package opensearch4s.internal

import scala.concurrent.duration.FiniteDuration

import opensearch4s.Refresh
import opensearch4s.http.{HttpMethod, HttpRequest, Repeat}

private[opensearch4s] final case class IndexTarget(
    name: String,
    refresh: Option[Refresh] = None,
    routing: Option[String] = None,
    timeout: Option[FiniteDuration] = None,
    requireAlias: Boolean = false,
    pipeline: Option[String] = None,
    conflictRetries: Int = 3,
):
  def admin(method: HttpMethod, segments: String*): HttpRequest =
    HttpRequest(method, name +: segments*)
      .withTimeout(timeout)
      .withRepeat(if method == HttpMethod.Get || method == HttpMethod.Head then Repeat.Always else Repeat.WhenRefused)

  def read(method: HttpMethod, segments: String*): HttpRequest = admin(method, segments*).withParams(routed).withRepeat(Repeat.Always)

  def write(method: HttpMethod, segments: String*): HttpRequest =
    admin(method, segments*).withParams(routed ++ refresh.map(policy => ("refresh", policy.rendered)))

  def update(segments: String*): HttpRequest = write(HttpMethod.Post, segments*).withParams(aliasOnly)

  def index(method: HttpMethod, segments: String*): HttpRequest =
    write(method, segments*).withParams(aliasOnly ++ pipeline.map(name => ("pipeline", name)))

  def writeByQuery(segment: String): HttpRequest =
    admin(HttpMethod.Post, segment).withParams(routed ++ refresh.map(_ => ("refresh", Refresh.Immediate.rendered))).withRepeat(Repeat.Never)

  private def aliasOnly: Vector[(String, String)] = if requireAlias then Vector("require_alias" -> "true") else Vector.empty

  private def routed: Vector[(String, String)] = routing.map(value => ("routing", value)).toVector
