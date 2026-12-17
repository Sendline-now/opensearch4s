package opensearch4s

import scala.concurrent.duration.FiniteDuration

import opensearch4s.json.JsonError
import opensearch4s.results.{BulkResult, ByQueryResult, MappingDifference}

final case class ErrorDetails private[opensearch4s] (
    status: Int,
    kind: String,
    reason: String,
    index: Option[String] = None,
    rootCauses: List[ErrorDetails.Cause] = Nil,
    causedBy: Option[ErrorDetails.Cause] = None,
):
  def message: String =
    val where  = index.fold("")(name => s" [$name]")
    val deeper = (rootCauses ++ causedBy).filter(cause => cause.reason.nonEmpty && cause.reason != reason).map(_.reason).distinct
    s"$status $kind$where: $reason${if deeper.isEmpty then "" else deeper.mkString(" (", "; ", ")")}"

object ErrorDetails:
  final case class Cause private[opensearch4s] (kind: String, reason: String)

sealed abstract class OpenSearchError(message: String, cause: Throwable = null) extends RuntimeException(message, cause)

object OpenSearchError:
  sealed abstract class Rejected(message: String) extends OpenSearchError(message):
    def details: ErrorDetails

  final case class InvalidRequest private[opensearch4s] (details: ErrorDetails)     extends Rejected(details.message)
  final case class Unauthorized private[opensearch4s] (details: ErrorDetails)       extends Rejected(details.message)
  final case class Forbidden private[opensearch4s] (details: ErrorDetails)          extends Rejected(details.message)
  final case class IndexNotFound private[opensearch4s] (details: ErrorDetails)      extends Rejected(details.message)
  final case class IndexAlreadyExists private[opensearch4s] (details: ErrorDetails) extends Rejected(details.message)
  final case class DocumentMissing private[opensearch4s] (details: ErrorDetails)    extends Rejected(details.message)
  final case class VersionConflict private[opensearch4s] (details: ErrorDetails)    extends Rejected(details.message)
  final case class TooManyRequests private[opensearch4s] (details: ErrorDetails)    extends Rejected(details.message)
  final case class Failed private[opensearch4s] (details: ErrorDetails)             extends Rejected(details.message)

  final case class Unreachable private[opensearch4s] (nodes: List[String], reason: Throwable)
      extends OpenSearchError(s"no node could be reached, out of ${nodes.mkString(", ")}: ${Option(reason.getMessage).getOrElse(reason.getClass.getSimpleName)}", reason)

  final case class ConnectionLost private[opensearch4s] (request: String, reason: Throwable) extends OpenSearchError(
        s"the connection broke before $request was answered; if that is a write, it may have been done: ${Option(reason.getMessage).getOrElse(reason.getClass.getSimpleName)}",
        reason,
      )

  final case class Timeout private[opensearch4s] (request: String, after: FiniteDuration) extends OpenSearchError(s"$request got no answer within $after")

  final case class NotAcknowledged private[opensearch4s] (request: String)
      extends OpenSearchError(s"$request was accepted, but the cluster did not confirm it in time; it may still be carried out")

  final case class CursorMismatch private[opensearch4s] () extends OpenSearchError("the cursor was made by a search with another sort")

  final case class DecodingFailed private[opensearch4s] (request: String, error: JsonError)
      extends OpenSearchError(s"the answer to $request does not fit: ${error.getMessage}", error)

  final case class BulkFailed private[opensearch4s] (result: BulkResult) extends OpenSearchError(
        s"${result.failures.size} of ${result.failures.size + result.written.size} bulk commands failed; the first: ${result.failures.head.error.message}"
      )

  final case class BulkInterrupted private[opensearch4s] (result: BulkResult, reason: Throwable) extends OpenSearchError(
        s"a bulk stopped after ${result.written.size} commands were done and ${result.failures.size} refused: ${reason.getMessage}",
        reason,
      )

  final case class SaveStreamFailed private[opensearch4s] (saved: Long, reason: Throwable) extends OpenSearchError(
        s"the stream stopped after its first $saved documents were saved: ${reason.getMessage}",
        reason,
      )

  final case class MappingMismatch private[opensearch4s] (differences: List[MappingDifference]) extends OpenSearchError(
        s"the index exists with another mapping: ${differences.mkString("; ")}"
      )

  final case class ByQueryFailed private[opensearch4s] (result: ByQueryResult, failures: Vector[ErrorDetails], timedOut: Boolean) extends OpenSearchError(
        s"stopped after ${result.updated} updated and ${result.deleted} deleted of ${result.total} documents: ${failures.headOption.fold("it timed out")(_.message)}"
      )

  final case class PartialResults private[opensearch4s] (timedOut: Boolean, reason: Option[ErrorDetails.Cause]) extends OpenSearchError(
        s"only a part of the index could be searched: ${
            if timedOut then "the time ran out" else reason.fold("some shards did not answer")(cause => s"${cause.kind}: ${cause.reason}")
          }"
      )

  private val SearchFailed = "search_phase_execution_exception"
  private val ShardsFailed = "Partial shards failure"
  private val ShardsAbsent = "Search rejected due to missing shards"

  private def isPartial(details: ErrorDetails): Boolean =
    details.kind == SearchFailed && (details.reason.startsWith(ShardsFailed) || details.causedBy.exists(_.reason.startsWith(ShardsAbsent)))

  private[opensearch4s] def rejected(details: ErrorDetails): OpenSearchError =
    (details.status, details.kind) match
      case (_, "index_not_found_exception")         => IndexNotFound(details)
      case (_, "resource_already_exists_exception") => IndexAlreadyExists(details)
      case (_, "document_missing_exception")        => DocumentMissing(details)
      case (409, _)                                 => VersionConflict(details)
      case (401, _)                                 => Unauthorized(details)
      case (403, _)                                 => Forbidden(details)
      case (429, _)                                 => TooManyRequests(details)
      case _ if isPartial(details)                  => PartialResults(timedOut = false, details.causedBy.orElse(details.rootCauses.headOption))
      case (400, _)                                 => InvalidRequest(details)
      case _                                        => Failed(details)
