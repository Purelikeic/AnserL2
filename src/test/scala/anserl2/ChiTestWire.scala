package anserl2

import chisel3._
import chisel3.util.Cat

/** CHI wire encoding for the local flat message bundles.
  * SPEC: IHI0050E.b §13.9: QoS begins at bit zero. The reference CHI link
  * explicitly orders top-level fields; this is distinct from Bundle.asUInt.
  * Nested fields retain their own specified bit layout (for example MemAttr).
  */
object ChiTestWire {
  def pack[T <: Bundle](message: T): UInt = Cat(message.getElements.map(_.asUInt))

  def unpack[T <: Bundle](flit: UInt, gen: T): T = {
    val message = Wire(gen.cloneType)
    var lsb = 0
    message.getElements.reverse.foreach { field =>
      val width = field.getWidth
      if (width > 0) {
        field := flit(lsb + width - 1, lsb).asTypeOf(field.cloneType)
        lsb += width
      }
    }
    message
  }
}
