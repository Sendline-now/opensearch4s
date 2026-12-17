package opensearch4s

enum BulkCommand[A, +Id]:
  case Save(document: A)
  case SaveVersion(document: A, version: Long)
  case Insert(document: A)
  case Update(id: Id, change: opensearch4s.Update[A])
  case Upsert(document: A, change: opensearch4s.Update[A])
  case Delete(id: Id)
  case DeleteVersion(id: Id, version: Long)
