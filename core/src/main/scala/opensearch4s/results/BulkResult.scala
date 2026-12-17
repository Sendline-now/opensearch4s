package opensearch4s.results

import opensearch4s.ErrorDetails

final case class BulkFailure private[opensearch4s] (position: Int, id: Option[String], error: ErrorDetails)

final case class BulkWritten private[opensearch4s] (position: Int, written: Written):
  export written.{id, outcome, version}

final case class BulkResult private[opensearch4s] (written: Vector[BulkWritten], failures: Vector[BulkFailure]):
  def isSuccess: Boolean = failures.isEmpty
  def isEmpty: Boolean   = written.isEmpty && failures.isEmpty
  def created: Int       = written.count(_.outcome == WriteOutcome.Created)
  def updated: Int       = written.count(_.outcome == WriteOutcome.Updated)
  def deleted: Int       = written.count(_.outcome == WriteOutcome.Deleted)

  private[opensearch4s] def ++(later: BulkResult): BulkResult =
    BulkResult((written ++ later.written).sortBy(_.position), (failures ++ later.failures).sortBy(_.position))

object BulkResult:
  private[opensearch4s] val Empty: BulkResult = BulkResult(Vector.empty, Vector.empty)
