package opensearch4s.http

import java.net.URI
import java.util.concurrent.CompletableFuture

import opensearch4s.ClientSettings

trait HttpBackend:
  def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]): CompletableFuture[HttpResponse]

  def close(): Unit

object HttpBackend:
  def jdk(settings: ClientSettings): HttpBackend = JdkHttpBackend(settings)
