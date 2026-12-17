package opensearch4s.aws

import java.net.URI
import javax.crypto.Mac
import java.util.HexFormat
import java.security.MessageDigest
import javax.crypto.spec.SecretKeySpec
import java.time.{Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import java.nio.charset.StandardCharsets.UTF_8

import opensearch4s.http.{Authentication, HttpRequest}

final case class AwsCredentials(accessKeyId: String, secretAccessKey: String, sessionToken: Option[String] = None):
  override def toString: String = s"AwsCredentials($accessKeyId, ***)"

enum AwsService(private[aws] val name: String):
  case Managed    extends AwsService("es")
  case Serverless extends AwsService("aoss")

final class AwsSigV4 private (region: String, service: String, credentials: () => AwsCredentials, now: () => Instant) extends Authentication:

  def headers(node: URI, request: HttpRequest): Vector[(String, String)] =
    val keys        = credentials()
    val instant     = now().atOffset(ZoneOffset.UTC)
    val timestamp   = AwsSigV4.Timestamp.format(instant)
    val day         = AwsSigV4.Day.format(instant)
    val payloadHash = AwsSigV4.hash(request.body)

    val added  = Vector("x-amz-date" -> timestamp) ++ keys.sessionToken.map("x-amz-security-token" -> _) ++ serverlessHash(payloadHash)
    val signed = (("host" -> AwsSigV4.hostOf(node)) +: added).sortBy(_._1)
    val names  = signed.map(_._1).mkString(";")

    val canonical = Vector(
      request.method.name,
      s"${Option(node.getRawPath).getOrElse("")}${request.path}".split("/", -1).map(HttpRequest.encode).mkString("/"),
      request.params.map((name, value) => (HttpRequest.encode(name), HttpRequest.encode(value))).sorted.map((name, value) => s"$name=$value").mkString("&"),
      signed.map((name, value) => s"$name:${value.trim}\n").mkString,
      names,
      payloadHash,
    ).mkString("\n")

    val scope     = s"$day/$region/$service/aws4_request"
    val toSign    = s"AWS4-HMAC-SHA256\n$timestamp\n$scope\n${AwsSigV4.hash(canonical.getBytes(UTF_8))}"
    val key       = Vector(day, region, service, "aws4_request").foldLeft(s"AWS4${keys.secretAccessKey}".getBytes(UTF_8))(AwsSigV4.hmac)
    val signature = HexFormat.of.formatHex(AwsSigV4.hmac(key, toSign))

    added :+ ("Authorization" -> s"AWS4-HMAC-SHA256 Credential=${keys.accessKeyId}/$scope, SignedHeaders=$names, Signature=$signature")
  end headers

  private def serverlessHash(payloadHash: String): Option[(String, String)] =
    Option.when(service == AwsService.Serverless.name)("x-amz-content-sha256" -> payloadHash)

object AwsSigV4:
  private val Timestamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
  private val Day       = DateTimeFormatter.ofPattern("yyyyMMdd")

  def apply(region: String, service: AwsService = AwsService.Managed)(credentials: () => AwsCredentials): AwsSigV4 =
    new AwsSigV4(region, service.name, credentials, () => Instant.now())

  def fromEnvironment(region: String, service: AwsService = AwsService.Managed): AwsSigV4 =
    def required(name: String): String = sys.env.getOrElse(name, throw IllegalStateException(s"$name is not set"))

    apply(region, service)(() => AwsCredentials(required("AWS_ACCESS_KEY_ID"), required("AWS_SECRET_ACCESS_KEY"), sys.env.get("AWS_SESSION_TOKEN")))
  end fromEnvironment

  private[aws] def at(region: String, service: String, credentials: AwsCredentials, instant: Instant): AwsSigV4 =
    new AwsSigV4(region, service, () => credentials, () => instant)

  private def hostOf(node: URI): String =
    val standard = node.getPort < 0 || (node.getScheme == "https" && node.getPort == 443) || (node.getScheme == "http" && node.getPort == 80)
    if standard then node.getHost else s"${node.getHost}:${node.getPort}"

  private def hash(bytes: Array[Byte]): String = HexFormat.of.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  private def hmac(key: Array[Byte], text: String): Array[Byte] =
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    mac.doFinal(text.getBytes(UTF_8))
