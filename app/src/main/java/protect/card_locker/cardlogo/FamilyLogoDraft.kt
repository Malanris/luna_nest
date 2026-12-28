package protect.card_locker.cardlogo

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData

/** A family editor's unsaved icon selection. No disk/cloud mutations during edit or cancel. */
class FamilyLogoDraft {
    sealed class Change {
        object Remove : Change()
        class Replace(val image: FamilyLogoOverrides.Prepared) : Change()
    }
    data class State(val busy: Boolean = true, val original: Bitmap? = null,
        val change: Change? = null, val error: Boolean = false) {
        val bitmap: Bitmap? get() = when (change) {
            null -> original
            Change.Remove -> null
            is Change.Replace -> change.image.bitmap
        }
    }
    private val mutable = MutableLiveData(State())
    val state: LiveData<State> get() = mutable
    val current: State get() = requireNotNull(mutable.value)
    private var key: String? = null

    /** A stable, per-family/card key is assigned before the editor is shown, even on Add. */
    fun bind(context: Context, value: String) {
        if (key == value) return
        key = value
        mutable.value = State()
        FamilyLogoOverrides.load(context, value) { bitmap ->
            if (key == value) mutable.value = State(busy = false, original = bitmap)
        }
    }

    fun select(context: Context, uri: Uri) {
        val bound = key ?: return
        if (current.busy) return
        mutable.value = current.copy(busy = true, error = false)
        FamilyLogoOverrides.prepare(context, uri) { image ->
            if (key == bound) mutable.value = current.copy(busy = false,
                change = image?.let { Change.Replace(it) } ?: current.change, error = image == null)
        }
    }

    fun remove() {
        if (current.busy || current.bitmap == null) return
        mutable.value = current.copy(change = if (current.original == null) null else Change.Remove, error = false)
    }

    fun acknowledgeError() {
        if (current.error) mutable.value = current.copy(error = false)
    }

    companion object {
        /** Only called by the successful family-record save callback. */
        fun commit(context: Context, key: String, change: Change?, callback: FamilyLogoOverrides.Result) = when (change) {
            null -> callback.complete(true)
            Change.Remove -> FamilyLogoOverrides.remove(context, key, callback)
            is Change.Replace -> FamilyLogoOverrides.store(context, key, change.image, callback)
        }
    }
}
