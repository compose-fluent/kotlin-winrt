@file:Suppress("NOTHING_TO_INLINE", "OVERRIDE_BY_INLINE")

package io.github.composefluent.winrt.runtime

@WindowsRuntimeType("struct(Windows.Foundation.Point;f4;f4)")
data class Point(
    val x: Float,
    val y: Float,
) {
    companion object Metadata : NativeStructAdapter<Point> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Point =
            Point(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
            )

        override inline fun write(
            value: Point,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
        }

        inline fun fromAbi(source: RawAddress): Point = read(source)

        inline fun copyTo(
            value: Point,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Size;f4;f4)")
data class Size(
    val width: Float,
    val height: Float,
) {
    companion object Metadata : NativeStructAdapter<Size> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("width", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("height", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Size =
            Size(
                width = readFloatField(source, 0),
                height = readFloatField(source, 4),
            )

        override inline fun write(
            value: Size,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.width)
            writeFloatField(destination, 4, value.height)
        }

        inline fun fromAbi(source: RawAddress): Size = read(source)

        inline fun copyTo(
            value: Size,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Rect;f4;f4;f4;f4)")
data class Rect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    companion object Metadata : NativeStructAdapter<Rect> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("width", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("height", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Rect =
            Rect(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
                width = readFloatField(source, 8),
                height = readFloatField(source, 12),
            )

        override inline fun write(
            value: Rect,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
            writeFloatField(destination, 8, value.width)
            writeFloatField(destination, 12, value.height)
        }

        inline fun fromAbi(source: RawAddress): Rect = read(source)

        inline fun copyTo(
            value: Rect,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}
