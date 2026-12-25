package app.smallthings.email.core.validation.input

import app.smallthings.email.core.validation.ValidationError
import app.smallthings.email.core.validation.ValidationOutcome
import net.thunderbird.components.core.outcome.Outcome

class BooleanInputField(
    override val value: Boolean? = null,
    override val error: ValidationError? = null,
    override val isValid: Boolean = false,
) : InputField<Boolean?> {
    override fun updateValue(value: Boolean?): BooleanInputField {
        return BooleanInputField(
            value = value,
            error = null,
            isValid = false,
        )
    }

    override fun updateError(error: ValidationError?): BooleanInputField {
        return BooleanInputField(
            value = value,
            error = error,
            isValid = false,
        )
    }

    override fun updateValidity(isValid: Boolean): BooleanInputField {
        if (isValid == this.isValid) return this

        return BooleanInputField(
            value = value,
            error = null,
            isValid = isValid,
        )
    }

    override fun updateFromValidationOutcome(outcome: ValidationOutcome): BooleanInputField {
        return when (outcome) {
            is Outcome.Success -> BooleanInputField(
                value = value,
                error = null,
                isValid = true,
            )

            is Outcome.Failure -> BooleanInputField(
                value = value,
                error = outcome.error,
                isValid = false,
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as BooleanInputField

        if (value != other.value) return false
        if (error != other.error) return false
        return isValid == other.isValid
    }

    override fun hashCode(): Int {
        var result = value?.hashCode() ?: 0
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + isValid.hashCode()
        return result
    }

    override fun toString(): String {
        return "BooleanInputField(value=$value, error=$error, isValid=$isValid)"
    }
}

/**
 * InputField is an interface defining the state of an input field.
 *
 * @param T The type of the value the input field holds.
 */
interface InputField<T> {
    val value: T
    val error: ValidationError?
    val isValid: Boolean

    /**
     * Updates the current value of the input field.
     *
     * @param value The new value to be set for the input field.
     * @return a new InputField instance with the updated value.
     */
    fun updateValue(value: T): InputField<T>

    /**
     * Updates the current error of the input field.
     *
     * @param error The new error to be set for the input field.
     */
    fun updateError(error: ValidationError?): InputField<T>

    /**
     * Updates the current validity of the input field.
     *
     * @param isValid The new validity to be set for the input field.
     */
    fun updateValidity(isValid: Boolean): InputField<T>

    /**
     * Checks if the input field currently has an error.
     *
     * @return a Boolean indicating whether the input field has an error.
     */
    fun hasError(): Boolean {
        return error != null
    }

    fun updateFromValidationOutcome(outcome: ValidationOutcome): InputField<T>
}

class IntegerInputField(
    override val value: Int? = null,
    override val error: ValidationError? = null,
    override val isValid: Boolean = false,
) : InputField<Int?> {

    override fun updateValue(value: Int?): IntegerInputField {
        return IntegerInputField(
            value = value,
            error = null,
            isValid = false,
        )
    }

    override fun updateError(error: ValidationError?): IntegerInputField {
        return IntegerInputField(
            value = value,
            error = error,
            isValid = false,
        )
    }

    override fun updateValidity(isValid: Boolean): IntegerInputField {
        if (isValid == this.isValid) return this

        return IntegerInputField(
            value = value,
            error = null,
            isValid = isValid,
        )
    }

    override fun updateFromValidationOutcome(outcome: ValidationOutcome): IntegerInputField {
        return when (outcome) {
            is Outcome.Success -> IntegerInputField(
                value = value,
                error = null,
                isValid = true,
            )

            is Outcome.Failure -> IntegerInputField(
                value = value,
                error = outcome.error,
                isValid = false,
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as IntegerInputField

        if (value != other.value) return false
        if (error != other.error) return false
        return isValid == other.isValid
    }

    override fun hashCode(): Int {
        var result = value?.hashCode() ?: 0
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + isValid.hashCode()
        return result
    }

    override fun toString(): String {
        return "IntegerInputField(value=$value, error=$error, isValid=$isValid)"
    }
}

class NumberInputField(
    override val value: Long? = null,
    override val error: ValidationError? = null,
    override val isValid: Boolean = false,
) : InputField<Long?> {

    override fun updateValue(value: Long?): NumberInputField {
        return NumberInputField(
            value = value,
            error = null,
            isValid = false,
        )
    }

    override fun updateError(error: ValidationError?): NumberInputField {
        return NumberInputField(
            value = value,
            error = error,
            isValid = false,
        )
    }

    override fun updateValidity(isValid: Boolean): NumberInputField {
        if (isValid == this.isValid) return this

        return NumberInputField(
            value = value,
            error = null,
            isValid = isValid,
        )
    }

    override fun updateFromValidationOutcome(outcome: ValidationOutcome): NumberInputField {
        return when (outcome) {
            is Outcome.Success -> NumberInputField(
                value = value,
                error = null,
                isValid = true,
            )

            is Outcome.Failure -> NumberInputField(
                value = value,
                error = outcome.error,
                isValid = false,
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as NumberInputField

        if (value != other.value) return false
        if (error != other.error) return false
        return isValid == other.isValid
    }

    override fun hashCode(): Int {
        var result = value?.hashCode() ?: 0
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + isValid.hashCode()
        return result
    }

    override fun toString(): String {
        return "NumberInputField(value=$value, error=$error, isValid=$isValid)"
    }
}

class StringInputField(
    override val value: String = "",
    override val error: ValidationError? = null,
    override val isValid: Boolean = false,
) : InputField<String> {

    override fun updateValue(value: String): StringInputField {
        return StringInputField(
            value = value,
            error = null,
            isValid = false,
        )
    }

    override fun updateError(error: ValidationError?): StringInputField {
        return StringInputField(
            value = value,
            error = error,
            isValid = false,
        )
    }

    override fun updateValidity(isValid: Boolean): StringInputField {
        if (isValid == this.isValid) return this

        return StringInputField(
            value = value,
            error = null,
            isValid = isValid,
        )
    }

    override fun updateFromValidationOutcome(outcome: ValidationOutcome): StringInputField {
        return when (outcome) {
            is Outcome.Success -> StringInputField(
                value = value,
                error = null,
                isValid = true,
            )

            is Outcome.Failure -> StringInputField(
                value = value,
                error = outcome.error,
                isValid = false,
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as StringInputField

        if (value != other.value) return false
        if (error != other.error) return false
        return isValid == other.isValid
    }

    override fun hashCode(): Int {
        var result = value.hashCode()
        result = 31 * result + (error?.hashCode() ?: 0)
        result = 31 * result + isValid.hashCode()
        return result
    }

    override fun toString(): String {
        return "StringInputField(value='$value', error=$error, isValid=$isValid)"
    }
}
