package opensearch4s.testkit

import java.net.URI
import java.util.concurrent.{CompletableFuture, ConcurrentLinkedQueue}

import opensearch4s.ClientSettings
import opensearch4s.json.JsonBytes
import opensearch4s.http.{HttpBackend, HttpMethod, HttpRequest, HttpResponse, RetryPolicy}

import scala.jdk.CollectionConverters.*

final case class RecordedRequest(
    node: String,
    method: HttpMethod,
    path: String,
    params: Map[String, String],
    body: String,
    contentType: String,
    headers: Map[String, String]
):
  override def toString: String = s"${method.name} $path"

enum Answer:
  case Json(status: Int, body: String, headers: Vector[(String, String)] = Vector.empty)
  case Broken(error: Throwable)
  case Never

object Answer:
  def ok(body: String): Answer = Json(200, body)

  def notFound: Answer = Json(404, "")

  def error(status: Int, kind: String, reason: String): Answer =
    val cause = s""""type":${JsonBytes.writeString(kind)},"reason":${JsonBytes.writeString(reason)}"""
    Json(status, s"""{"error":{"root_cause":[{$cause}],$cause},"status":$status}""")

  def acknowledged: Answer = ok("""{"acknowledged":true}""")

  def saved(id: String): Answer = ok(s"{${savedBody(id)}}")

  def savedAll(ids: String*): Answer = ok(ids.map(id => s"""{"index":{"status":200,${savedBody(id)}}}""").mkString("""{"errors":false,"items":[""", ",", "]}"))

  private def savedBody(id: String): String =
    s""""_index":"index","_id":${JsonBytes.writeString(
        id
      )},"_version":1,"result":"created","_shards":{"total":1,"successful":1,"failed":0},"_seq_no":0,"_primary_term":1"""

  def hits(sources: String*): Answer = ok(hitsBody(sources, None))

  def scrolled(scrollId: String)(sources: String*): Answer = ok(hitsBody(sources, Some(scrollId)))

  private def hitsBody(sources: Seq[String], scrollId: Option[String]): String =
    val hits   = sources.zipWithIndex.map((source, i) => s"""{"_index":"index","_id":"${i + 1}","_score":1.0,"_source":$source}""")
    val scroll = scrollId.fold("")(id => s""""_scroll_id":${JsonBytes.writeString(id)},""")
    s"""{$scroll"took":1,"timed_out":false,"_shards":{"total":1,"successful":1,"skipped":0,"failed":0},""" +
      s""""hits":{"total":{"value":${sources.size},"relation":"eq"},"max_score":1.0,"hits":[${hits.mkString(",")}]}}"""
  end hitsBody

final class FakeBackend private (respond: RecordedRequest => Answer) extends HttpBackend:
  private val recorded  = ConcurrentLinkedQueue[RecordedRequest]()
  private val abandoned = ConcurrentLinkedQueue[RecordedRequest]()

  @volatile private var closed = false

  def requests: List[RecordedRequest]  = recorded.asScala.toList
  def cancelled: List[RecordedRequest] = abandoned.asScala.toList
  def isClosed: Boolean                = closed

  def send(node: URI, request: HttpRequest, headers: Vector[(String, String)]): CompletableFuture[HttpResponse] =
    val seen = RecordedRequest(node.toString, request.method, request.path, request.params.toMap, request.bodyText, request.contentType, headers.toMap)
    recorded.add(seen): Unit

    respond(seen) match
      case Answer.Json(status, body, headers) => CompletableFuture.completedFuture(HttpResponse(status, body.getBytes("UTF-8"), headers))
      case Answer.Broken(error)               => CompletableFuture.failedFuture(error)
      case Answer.Never                       =>
        new CompletableFuture[HttpResponse]:
          override def cancel(mayInterruptIfRunning: Boolean): Boolean =
            if !isDone then abandoned.add(seen): Unit
            super.cancel(mayInterruptIfRunning)
  end send

  def close(): Unit = closed = true

object FakeBackend:
  val Settings: ClientSettings = ClientSettings.of("http://localhost:9200").withRetryPolicy(RetryPolicy.Never)

  def answering(respond: PartialFunction[RecordedRequest, Answer]): FakeBackend =
    new FakeBackend(
      respond.applyOrElse(_, (request: RecordedRequest) => Answer.error(400, "no_answer_prepared", s"FakeBackend was not told how to answer $request"))
    )

  def inOrder(answers: Answer*): FakeBackend =
    val left = ConcurrentLinkedQueue[Answer](answers.asJava)
    new FakeBackend(request => Option(left.poll()).getOrElse(Answer.error(400, "no_answer_left", s"FakeBackend has no answer left for $request")))
