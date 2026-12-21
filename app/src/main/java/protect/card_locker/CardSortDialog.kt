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
    onSort: (LoyaltyCardOrder, LoyaltyCardOrderDirection) -> Unit,
) {
    var selected = options.indexOf(order).coerceAtLeast(0)
    val binding = SortingOptionBinding.inflate(LayoutInflater.from(context), null, false)
    binding.checkBoxReverse.isChecked = direction == LoyaltyCardOrderDirection.Descending
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.sort_by)
        .setView(binding.root)
        .setSingleChoiceItems(labels, selected) { _, which -> selected = which }
        .setPositiveButton(R.string.sort) { _, _ ->
            onSort(options[selected], if (binding.checkBoxReverse.isChecked)
                LoyaltyCardOrderDirection.Descending else LoyaltyCardOrderDirection.Ascending)
        }
        .setNegativeButton(R.string.cancel, null)
        .show()
}
