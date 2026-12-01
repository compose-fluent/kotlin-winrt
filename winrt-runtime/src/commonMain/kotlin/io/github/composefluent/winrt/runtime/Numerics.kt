@file:Suppress("NOTHING_TO_INLINE", "OVERRIDE_BY_INLINE")

package io.github.composefluent.winrt.runtime

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Vector2;f4;f4)")
data class Vector2(
    val x: Float,
    val y: Float,
) {
    companion object Metadata : NativeStructAdapter<Vector2> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Vector2 =
            Vector2(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
            )

        override inline fun write(
            value: Vector2,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
        }

        inline fun fromAbi(source: RawAddress): Vector2 = read(source)

        inline fun copyTo(
            value: Vector2,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Vector3;f4;f4;f4)")
data class Vector3(
    val x: Float,
    val y: Float,
    val z: Float,
) {
    companion object Metadata : NativeStructAdapter<Vector3> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("z", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Vector3 =
            Vector3(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
                z = readFloatField(source, 8),
            )

        override inline fun write(
            value: Vector3,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
            writeFloatField(destination, 8, value.z)
        }

        inline fun fromAbi(source: RawAddress): Vector3 = read(source)

        inline fun copyTo(
            value: Vector3,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Vector4;f4;f4;f4;f4)")
data class Vector4(
    val x: Float,
    val y: Float,
    val z: Float,
    val w: Float,
) {
    companion object Metadata : NativeStructAdapter<Vector4> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("x", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("y", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("z", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("w", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Vector4 =
            Vector4(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
                z = readFloatField(source, 8),
                w = readFloatField(source, 12),
            )

        override inline fun write(
            value: Vector4,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
            writeFloatField(destination, 8, value.z)
            writeFloatField(destination, 12, value.w)
        }

        inline fun fromAbi(source: RawAddress): Vector4 = read(source)

        inline fun copyTo(
            value: Vector4,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Quaternion;f4;f4;f4;f4)")
data class Quaternion(
    val x: Float,
    val y: Float,
    val z: Float,
    val w: Float,
) {
    companion object Metadata : NativeStructAdapter<Quaternion> {
        override val layout: NativeStructLayout = Vector4.Metadata.layout

        override inline fun read(source: RawAddress): Quaternion =
            Quaternion(
                x = readFloatField(source, 0),
                y = readFloatField(source, 4),
                z = readFloatField(source, 8),
                w = readFloatField(source, 12),
            )

        override inline fun write(
            value: Quaternion,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.x)
            writeFloatField(destination, 4, value.y)
            writeFloatField(destination, 8, value.z)
            writeFloatField(destination, 12, value.w)
        }

        inline fun fromAbi(source: RawAddress): Quaternion = read(source)

        inline fun copyTo(
            value: Quaternion,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Matrix3x2;f4;f4;f4;f4;f4;f4)")
data class Matrix3x2(
    val m11: Float,
    val m12: Float,
    val m21: Float,
    val m22: Float,
    val m31: Float,
    val m32: Float,
) {
    companion object Metadata : NativeStructAdapter<Matrix3x2> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("m11", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m12", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m21", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m22", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m31", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m32", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Matrix3x2 =
            Matrix3x2(
                m11 = readFloatField(source, 0),
                m12 = readFloatField(source, 4),
                m21 = readFloatField(source, 8),
                m22 = readFloatField(source, 12),
                m31 = readFloatField(source, 16),
                m32 = readFloatField(source, 20),
            )

        override inline fun write(
            value: Matrix3x2,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.m11)
            writeFloatField(destination, 4, value.m12)
            writeFloatField(destination, 8, value.m21)
            writeFloatField(destination, 12, value.m22)
            writeFloatField(destination, 16, value.m31)
            writeFloatField(destination, 20, value.m32)
        }

        inline fun fromAbi(source: RawAddress): Matrix3x2 = read(source)

        inline fun copyTo(
            value: Matrix3x2,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Matrix4x4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4;f4)")
data class Matrix4x4(
    val m11: Float,
    val m12: Float,
    val m13: Float,
    val m14: Float,
    val m21: Float,
    val m22: Float,
    val m23: Float,
    val m24: Float,
    val m31: Float,
    val m32: Float,
    val m33: Float,
    val m34: Float,
    val m41: Float,
    val m42: Float,
    val m43: Float,
    val m44: Float,
) {
    companion object Metadata : NativeStructAdapter<Matrix4x4> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeScalarFieldSpec("m11", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m12", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m13", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m14", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m21", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m22", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m23", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m24", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m31", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m32", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m33", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m34", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m41", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m42", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m43", NativeStructScalarKind.FLOAT32),
                NativeScalarFieldSpec("m44", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Matrix4x4 =
            Matrix4x4(
                m11 = readFloatField(source, 0),
                m12 = readFloatField(source, 4),
                m13 = readFloatField(source, 8),
                m14 = readFloatField(source, 12),
                m21 = readFloatField(source, 16),
                m22 = readFloatField(source, 20),
                m23 = readFloatField(source, 24),
                m24 = readFloatField(source, 28),
                m31 = readFloatField(source, 32),
                m32 = readFloatField(source, 36),
                m33 = readFloatField(source, 40),
                m34 = readFloatField(source, 44),
                m41 = readFloatField(source, 48),
                m42 = readFloatField(source, 52),
                m43 = readFloatField(source, 56),
                m44 = readFloatField(source, 60),
            )

        override inline fun write(
            value: Matrix4x4,
            destination: RawAddress,
        ) {
            writeFloatField(destination, 0, value.m11)
            writeFloatField(destination, 4, value.m12)
            writeFloatField(destination, 8, value.m13)
            writeFloatField(destination, 12, value.m14)
            writeFloatField(destination, 16, value.m21)
            writeFloatField(destination, 20, value.m22)
            writeFloatField(destination, 24, value.m23)
            writeFloatField(destination, 28, value.m24)
            writeFloatField(destination, 32, value.m31)
            writeFloatField(destination, 36, value.m32)
            writeFloatField(destination, 40, value.m33)
            writeFloatField(destination, 44, value.m34)
            writeFloatField(destination, 48, value.m41)
            writeFloatField(destination, 52, value.m42)
            writeFloatField(destination, 56, value.m43)
            writeFloatField(destination, 60, value.m44)
        }

        inline fun fromAbi(source: RawAddress): Matrix4x4 = read(source)

        inline fun copyTo(
            value: Matrix4x4,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}

@WindowsRuntimeType("struct(Windows.Foundation.Numerics.Plane;struct(Windows.Foundation.Numerics.Vector3;f4;f4;f4);f4)")
data class Plane(
    val normal: Vector3,
    val d: Float,
) {
    companion object Metadata : NativeStructAdapter<Plane> {
        override val layout: NativeStructLayout =
            NativeStructLayout.sequential(
                NativeNestedStructFieldSpec("normal", Vector3.Metadata.layout),
                NativeScalarFieldSpec("d", NativeStructScalarKind.FLOAT32),
            )

        override inline fun read(source: RawAddress): Plane =
            Plane(
                normal = Vector3.Metadata.read(source),
                d = readFloatField(source, 12),
            )

        override inline fun write(
            value: Plane,
            destination: RawAddress,
        ) {
            Vector3.Metadata.write(value.normal, destination)
            writeFloatField(destination, 12, value.d)
        }

        inline fun fromAbi(source: RawAddress): Plane = read(source)

        inline fun copyTo(
            value: Plane,
            destination: RawAddress,
        ) {
            write(value, destination)
        }
    }
}
