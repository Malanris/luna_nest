package protect.card_locker

import android.content.Context
import android.view.LayoutInflater
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import protect.card_locker.DBHelper.LoyaltyCardOrder
import protect.card_locker.DBHelper.LoyaltyCardOrderDirection
import protect.card_locker.databinding.SortingOptionBinding

internal fun showCardSortDialog(
    context: Context,
    options: List<LoyaltyCardOrder>,
    labels: Array<out CharSequence>,
    order: LoyaltyCardOrder,
    direction: LoyaltyCardOrderDirection,
    distanceSelected: Boolean = false,
    onDistanceSort: (() -> Unit)? = null,
    onSort: (LoyaltyCardOrder, LoyaltyCardOrderDirection) -> Unit,
) {
    val hasDistance = onDistanceSort != null
    val distanceIndex = options.size
    val displayedLabels = if (hasDistance) labels.toList().plus(context.getText(R.string.nearby_cards_sort_distance)).toTypedArray() else labels
    var selected = if (hasDistance && distanceSelected) distanceIndex else options.indexOf(order).coerceAtLeast(0)
    val binding = SortingOptionBinding.inflate(LayoutInflater.from(context), null, false)
    binding.checkBoxReverse.isChecked = direction == LoyaltyCardOrderDirection.Descending
    binding.checkBoxReverse.isEnabled = !hasDistance || selected != distanceIndex
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.sort_by)
        .setView(binding.root)
        .setSingleChoiceItems(displayedLabels, selected) { _, which ->
            selected = which
            binding.checkBoxReverse.isEnabled = !hasDistance || selected != distanceIndex
        }
        .setPositiveButton(R.string.sort) { _, _ ->
            if (hasDistance && selected == distanceIndex) onDistanceSort?.invoke()
            else onSort(options[selected], if (binding.checkBoxReverse.isChecked)
                LoyaltyCardOrderDirection.Descending else LoyaltyCardOrderDirection.Ascending)
        }
        .setNegativeButton(R.string.cancel, null)
        .show()
}
