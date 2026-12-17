package opensearch4s

import opensearch4s.json.JsonCodec
import opensearch4s.fields.{FieldDeclarations, MappingNode}

abstract class Fields[A](using val fieldsCodec: JsonCodec[A]):
  private[opensearch4s] val mappingNodes: MappingNode.Registry = MappingNode.Registry()

  protected final val field: FieldDeclarations[A] = FieldDeclarations(fieldsCodec, mappingNodes)

  final def undeclaredFields: List[String] =
    val declared = mappingNodes.names
    fieldsCodec.fieldNames.filterNot(declared)
