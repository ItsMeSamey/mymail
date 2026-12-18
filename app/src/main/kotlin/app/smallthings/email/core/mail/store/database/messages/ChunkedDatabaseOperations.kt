package app.smallthings.email.legacy.storage.messages

internal inline fun <T> performChunkedOperation(
    arguments: Collection<T>,
    argumentTransformation: (T) -> String,
    chunkSize: Int = 500,
    operation: (Array<String>) -> Unit,
) {
    require(arguments.isNotEmpty()) { "'arguments' must not be empty" }
    require(chunkSize in 1..1000) { "'chunkSize' needs to be in 1..1000" }

    val iterator = arguments.iterator()
    var left = arguments.size
    while (left > 0) {
        val count = minOf(chunkSize, left)
        operation(Array(count) { argumentTransformation(iterator.next()) })
        left -= count
    }
}
