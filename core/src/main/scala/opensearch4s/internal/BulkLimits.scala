package opensearch4s.internal

import opensearch4s.http.RetryPolicy

private[opensearch4s] final case class BulkLimits(maxBytes: Int, retryPolicy: RetryPolicy)
