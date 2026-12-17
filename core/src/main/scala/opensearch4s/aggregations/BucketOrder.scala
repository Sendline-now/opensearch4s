package opensearch4s.aggregations

enum BucketOrder:
  case CountDescending
  case CountAscending
  case KeyAscending
  case KeyDescending
  case By(aggregation: String, descending: Boolean = true)

  private[opensearch4s] def rendered: (String, String) =
    this match
      case CountDescending             => ("_count", "desc")
      case CountAscending              => ("_count", "asc")
      case KeyAscending                => ("_key", "asc")
      case KeyDescending               => ("_key", "desc")
      case By(aggregation, descending) => (aggregation, if descending then "desc" else "asc")
