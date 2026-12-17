package opensearch4s.results

enum WriteOutcome:
  case Created, Updated, Deleted, Unchanged, Missing

final case class DocumentVersion(seqNo: Long, primaryTerm: Long)

final case class Written private[opensearch4s] (id: String, outcome: WriteOutcome, version: Option[DocumentVersion])

final case class Versioned[A](document: A, version: DocumentVersion):
  def map[B](f: A => B): Versioned[B] = Versioned(f(document), version)

final case class ByQueryResult private[opensearch4s] (total: Long, updated: Long, deleted: Long, versionConflicts: Long)
