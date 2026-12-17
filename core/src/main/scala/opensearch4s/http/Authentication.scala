package opensearch4s.http

import java.net.URI
import java.util.Base64
import java.nio.charset.StandardCharsets.UTF_8

trait Authentication:
  def headers(node: URI, request: HttpRequest): Vector[(String, String)]

object Authentication:
  val None: Authentication = (_, _) => Vector.empty

  def basic(user: String, password: String): Authentication =
    val header = Vector("Authorization" -> s"Basic ${Base64.getEncoder.encodeToString(s"$user:$password".getBytes(UTF_8))}")
    (_, _) => header

  def bearer(token: () => String): Authentication = (_, _) => Vector("Authorization" -> s"Bearer ${token()}")
