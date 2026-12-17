package opensearch4s.aws

import java.net.URI
import java.time.Instant

import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.matchers.should.Matchers

import opensearch4s.http.{HttpMethod, HttpRequest}

final class AwsSigV4Spec extends AnyWordSpec, Matchers:
  private val credentials = AwsCredentials("AKIDEXAMPLE", "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY")
  private val instant     = Instant.parse("2015-08-30T12:36:00Z")
  private val node        = URI.create("https://example.amazonaws.com")

  private def signed(request: HttpRequest, service: String = "service", keys: AwsCredentials = credentials): Map[String, String] =
    AwsSigV4.at("us-east-1", service, keys, instant).headers(node, request).toMap

  "The AWS signature" should {

    "match the get-vanilla vector of the AWS test suite" in {
      signed(HttpRequest(HttpMethod.Get)) shouldBe Map(
        "x-amz-date"    -> "20150830T123600Z",
        "Authorization" -> ("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, SignedHeaders=host;x-amz-date, " +
          "Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31"),
      )
    }

    "match the get-vanilla-query-order vector, whatever order the parameters come in" in {
      val request = HttpRequest(HttpMethod.Get).withParam("Param2", "value2").withParam("Param1", "value1")
      signed(request)("Authorization") should endWith("Signature=b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500")
    }

    "cover the session token, and the body hash that serverless asks for" in {
      val headers = signed(HttpRequest(HttpMethod.Get), service = "aoss", keys = credentials.copy(sessionToken = Some("token")))
      headers("x-amz-security-token") shouldBe "token"
      headers("x-amz-content-sha256") shouldBe "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
      headers("Authorization") should include("SignedHeaders=host;x-amz-content-sha256;x-amz-date;x-amz-security-token")
    }

    "cover the path that the node's address has before that of the request" in {
      def of(node: String, request: HttpRequest): Map[String, String] =
        AwsSigV4.at("us-east-1", "es", credentials, instant).headers(URI.create(node), request).toMap

      of("https://example.amazonaws.com/search", HttpRequest(HttpMethod.Get, "books")) shouldBe
        of("https://example.amazonaws.com", HttpRequest(HttpMethod.Get, "search", "books"))
    }

    "not print the secret" in {
      credentials.toString should not include "wJalr"
    }
  }
