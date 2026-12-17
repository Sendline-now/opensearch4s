package opensearch4s.json

import scala.annotation.publicInBinary
import scala.quoted.{Expr, Quotes, Type, Varargs}

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonWriter}

object ProductMacro:

  inline def storedNames[A]: Array[String] = ${ storedNamesOf[A] }

  inline def notStored[A]: Array[Boolean] = ${ notStoredOf[A] }

  inline def codecs[A]: () => Array[JsonCodec[Any]] = ${ codecsOf[A] }

  inline def defaults[A]: Map[Int, () => Any] = ${ defaultsOf[A] }

  @publicInBinary private[opensearch4s] def params(using quotes: Quotes)(owner: quotes.reflect.Symbol): List[quotes.reflect.Symbol] =
    owner.primaryConstructor.paramSymss.find(_.headOption.exists(_.isTerm)).getOrElse(Nil)

  @publicInBinary private[opensearch4s] def isNotStored(using quotes: Quotes)(param: quotes.reflect.Symbol): Boolean =
    import quotes.reflect.*

    param.hasAnnotation(TypeRepr.of[notStored].typeSymbol)

  private def fieldsOf(using quotes: Quotes)(tpe: quotes.reflect.TypeRepr): List[quotes.reflect.Symbol] =
    if tpe.isSingleton then Nil else params(tpe.typeSymbol)

  private def storedName(using quotes: Quotes)(param: quotes.reflect.Symbol): Option[String] =
    import quotes.reflect.*

    param.getAnnotation(TypeRepr.of[stored].typeSymbol).map {
      case Apply(_, List(Literal(StringConstant(name)))) if name.nonEmpty => name
      case other                                                          =>
        report.errorAndAbort(s"@stored on '${param.name}' takes the stored name as a non-empty string literal, got ${other.show}")
    }
  end storedName

  @publicInBinary private[json] def storedNamesOf[A: Type](using quotes: Quotes): Expr[Array[String]] =
    import quotes.reflect.*

    val names = fieldsOf(TypeRepr.of[A]).map(param => storedName(param).fold('{ null: String })(name => Expr(name)))
    '{ Array[String](${ Varargs(names) }*) }

  @publicInBinary private[json] def notStoredOf[A: Type](using quotes: Quotes): Expr[Array[Boolean]] =
    import quotes.reflect.*

    val flags = fieldsOf(TypeRepr.of[A]).map(param => Expr(isNotStored(param)))
    '{ Array[Boolean](${ Varargs(flags) }*) }

  @publicInBinary private[json] def codecsOf[A: Type](using quotes: Quotes): Expr[() => Array[JsonCodec[Any]]] =
    import quotes.reflect.*

    val tpe   = TypeRepr.of[A]
    val owner = tpe.typeSymbol

    val codecs = fieldsOf(tpe).map { param =>
      tpe.memberType(owner.caseFields.find(_.name == param.name).getOrElse(param)).asType match
        case '[t] =>
          if isNotStored(param)
          then
            if param.flags.is(Flags.HasDefault) then '{ NotStoredCodec }
            else if TypeRepr.of[t] <:< TypeRepr.of[Option[?]] then '{ NotStoredOptionCodec }
            else report.errorAndAbort(s"@notStored '${param.name}' of ${owner.name} is never read, so it needs a default value or an Option type")
          else
            Expr.summon[JsonCodec[t]] match
              case Some(codec) => '{ $codec.asInstanceOf[JsonCodec[Any]] }
              case None        =>
                report.errorAndAbort(
                  s"No JsonCodec[${Type.show[t]}] for the field '${param.name}' of ${owner.name}. Give the type `derives JsonCodec`, " +
                    "write a given for it, or mark the field @notStored if it is not to be kept in the document."
                )
    }

    '{ () => Array[JsonCodec[Any]](${ Varargs(codecs) }*) }
  end codecsOf

  @publicInBinary private[json] def defaultsOf[A: Type](using quotes: Quotes): Expr[Map[Int, () => Any]] =
    import quotes.reflect.*

    val tpe       = TypeRepr.of[A].dealias
    val owner     = tpe.typeSymbol
    val companion = owner.companionModule

    val typeArgs = tpe match
      case AppliedType(_, args) => args
      case _                    => Nil

    val declared = if !owner.isClassDef || companion == Symbol.noSymbol then Nil else params(owner)

    val entries = declared.zipWithIndex.collect {
      case (param, index) if param.flags.is(Flags.HasDefault) =>
        companion.declaredMethod(s"$$lessinit$$greater$$default$$${index + 1}").headOption.map { getter =>
          val selected = Ref(companion).select(getter)
          val applied  = if getter.paramSymss.headOption.exists(_.exists(_.isType)) then selected.appliedToTypes(typeArgs) else selected
          '{ (${ Expr(index) }, () => ${ applied.asExprOf[Any] }) }
        }
    }.flatten

    '{ Map[Int, () => Any](${ Varargs(entries) }*) }
  end defaultsOf

  @publicInBinary private[json] object NotStoredCodec extends JsonCodec[Any]:
    def encode(out: JsonWriter, value: Any): Unit = throw IllegalStateException("a @notStored field is never written")
    def decode(in: JsonReader): Any               = throw IllegalStateException("a @notStored field is never read")

  @publicInBinary private[json] object NotStoredOptionCodec extends JsonCodec[Any]:
    def encode(out: JsonWriter, value: Any): Unit = throw IllegalStateException("a @notStored field is never written")
    def decode(in: JsonReader): Any               = throw IllegalStateException("a @notStored field is never read")
    override def onMissing: Option[Any]           = Some(None)
