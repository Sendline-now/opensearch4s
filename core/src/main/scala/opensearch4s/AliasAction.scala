package opensearch4s

enum AliasAction:
  case Add(index: String, alias: String, isWriteIndex: Boolean = false)
  case Remove(index: String, alias: String)
  case RemoveIndex(index: String)
