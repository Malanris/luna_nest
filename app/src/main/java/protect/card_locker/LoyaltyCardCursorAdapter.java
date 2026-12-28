package protect.card_locker;

import android.content.Context;
import android.content.SharedPreferences;
import protect.card_locker.cardlogo.BrandLogos;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.SparseBooleanArray;
import android.util.TypedValue;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.BlendModeColorFilterCompat;
import androidx.core.graphics.BlendModeCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;

import java.math.BigDecimal;
import java.text.DateFormat;
import java.util.ArrayList;

import protect.card_locker.databinding.LoyaltyCardLayoutBinding;
import protect.card_locker.preferences.Settings;

public class LoyaltyCardCursorAdapter extends BaseCursorAdapter<LoyaltyCardCursorAdapter.LoyaltyCardListItemViewHolder> {
    private int mCurrentSelectedIndex = -1;
    boolean mDarkModeEnabled;
    public final Context mContext;
    private final CardAdapterListener mListener;
    private final LoyaltyCardListDisplayOptionsManager mLoyaltyCardListDisplayOptions;
    protected SparseBooleanArray mSelectedItems;
    protected SparseBooleanArray mAnimationItemsIndex;
    private boolean mReverseAllAnimations = false;
    private java.util.Map<Integer, Double> nearbyDistances = java.util.Collections.emptyMap();

    private static final Object DISTANCE_PAYLOAD = new Object();
    public void setNearbyDistances(java.util.Map<Integer, Double> distances) {
        nearbyDistances = new java.util.HashMap<>(distances);
    }

    public void updateNearbyDistances(java.util.Map<Integer, Double> distances) {
        if (nearbyDistances.equals(distances)) return;
        setNearbyDistances(distances);
        // Only rendered label payloads; do not reparse records or reload their images.
        if (getItemCount() > 0) notifyItemRangeChanged(0, getItemCount(), DISTANCE_PAYLOAD);
    }

    @Override public void onBindViewHolder(@NonNull LoyaltyCardListItemViewHolder holder, int position,
            @NonNull java.util.List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.stream().allMatch(payload -> payload == DISTANCE_PAYLOAD)) {
            bindNearbyDistance(holder, (int) getItemId(position));
        } else {
            super.onBindViewHolder(holder, position, payloads);
        }
    }

    private void bindNearbyDistance(LoyaltyCardListItemViewHolder holder, int id) {
        Double distance = nearbyDistances.get(id);
        if (distance == null || Double.isNaN(distance) || Double.isInfinite(distance) || distance < 0) {
            holder.mNearbyDistanceField.setVisibility(View.GONE);
            holder.mNearbyDistanceField.setText(null);
        } else {
            int meters = (int) Math.max(100, Math.round(distance / 100) * 100);
            holder.mNearbyDistanceField.setText(mContext.getString(R.string.nearby_distance, meters));
            holder.mNearbyDistanceField.setVisibility(View.VISIBLE);
        }
    }
    private static final java.util.concurrent.ThreadPoolExecutor THUMBNAIL_WORKER =
            new java.util.concurrent.ThreadPoolExecutor(2, 2, 30, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(32));
    private static class Thumbnail {
        final Bitmap bitmap;
        final boolean automatic;
        Thumbnail(Bitmap bitmap, boolean automatic) { this.bitmap = bitmap; this.automatic = automatic; }
    }
    private final LruCache<Integer, Thumbnail> thumbnailCache = new LruCache<Integer, Thumbnail>(12 * 1024 * 1024) {
        @Override protected int sizeOf(Integer id, Thumbnail result) {
            return 64 * 1024 + (result.bitmap == null ? 0 : result.bitmap.getByteCount());
        }
    };
    private int thumbnailGeneration;

    public void invalidateThumbnails() {
        thumbnailGeneration++;
        thumbnailCache.evictAll();
    }

    private Thumbnail readThumbnail(Context context, int id, String store) {
        // Bounded-size list thumbnails, not the original full-resolution card photo.
        java.io.File file = Utils.retrieveCardImageAsFile(context, id, ImageLocationType.icon);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        Bitmap icon = null;
        if (options.outWidth > 0 && options.outHeight > 0) {
            int sample = 1;
            while (Math.max(options.outWidth, options.outHeight) / sample > 512) sample *= 2;
            options.inSampleSize = sample;
            options.inJustDecodeBounds = false;
            icon = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        }
        if (icon != null) return new Thumbnail(icon, false);
        icon = BrandLogos.cachedBitmap(context, store);
        return new Thumbnail(icon, icon != null);
    }

    private void renderThumbnail(LoyaltyCardListItemViewHolder holder, LoyaltyCard card, Thumbnail thumbnail) {
        Bitmap bitmap = thumbnail == null ? null : thumbnail.bitmap;
        boolean automatic = thumbnail != null && thumbnail.automatic;
        holder.setStoreField(automatic || (bitmap != null && mLoyaltyCardListDisplayOptions.showingNameBelowThumbnail())
                ? card.store : null);
        Utils.setIconOrTextWithBackground(mContext, card, bitmap, holder.mCardIcon, holder.mCardText,
                new Settings(mContext).getPreferredColumnCount());
        if (automatic) holder.mCardIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
    }

    private void requestThumbnail(LoyaltyCardListItemViewHolder holder, LoyaltyCard card, int token) {
        int generation = thumbnailGeneration;
        Context app = mContext.getApplicationContext();
        try {
            THUMBNAIL_WORKER.execute(() -> {
                Thumbnail decoded;
                try { decoded = readThumbnail(app, card.id, card.store); }
                catch (RuntimeException error) { decoded = new Thumbnail(null, false); }
                final Thumbnail result = decoded;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    if (generation != thumbnailGeneration) return;
                    thumbnailCache.put(card.id, result);
                    if (holder.thumbnailToken != token || holder.boundCardId != card.id) return;
                    renderThumbnail(holder, card, result);
                    boolean top = holder.mStoreField.getVisibility() == View.VISIBLE || holder.mNoteField.getVisibility() == View.VISIBLE;
                    boolean bottom = holder.mCardIdField.getVisibility() == View.VISIBLE || holder.mBalanceField.getVisibility() == View.VISIBLE
                            || holder.mValidFromField.getVisibility() == View.VISIBLE || holder.mExpiryField.getVisibility() == View.VISIBLE;
                    holder.mDivider.setVisibility(top && bottom ? View.VISIBLE : View.GONE);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Fast scroll may saturate the bounded queue; the next bind can retry, never block UI.
        }
    }

    @Override public void onViewRecycled(@NonNull LoyaltyCardListItemViewHolder holder) {
        holder.thumbnailToken++;
        holder.boundCardId = -1;
        super.onViewRecycled(holder);
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener logoListener = (preferences, key) -> {
        if (BrandLogos.REVISION_KEY.equals(key) || BrandLogos.ENABLED_KEY.equals(key) || BrandLogos.SERVER_KEY.equals(key) || BrandLogos.WIKI_KEY.equals(key)) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { invalidateThumbnails(); notifyDataSetChanged(); });
        }
    };

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        BrandLogos.preferences(mContext).registerOnSharedPreferenceChangeListener(logoListener);
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        BrandLogos.preferences(mContext).unregisterOnSharedPreferenceChangeListener(logoListener);
        super.onDetachedFromRecyclerView(recyclerView);
    }


    public LoyaltyCardCursorAdapter(Context inputContext, Cursor inputCursor, CardAdapterListener inputListener, Runnable inputSwapCursorCallback) {
        super(inputCursor, DBHelper.LoyaltyCardDbIds.ID);
        setHasStableIds(true);
        mContext = inputContext;
        mListener = inputListener;

        Runnable refreshCardsCallback = () -> notifyDataSetChanged();

        mLoyaltyCardListDisplayOptions = new LoyaltyCardListDisplayOptionsManager(mContext, refreshCardsCallback, inputSwapCursorCallback);
        mSelectedItems = new SparseBooleanArray();
        mAnimationItemsIndex = new SparseBooleanArray();

        mDarkModeEnabled = Utils.isDarkModeEnabled(inputContext);

        swapCursor(inputCursor);
    }

    public void showDisplayOptionsDialog() {
        mLoyaltyCardListDisplayOptions.showDisplayOptionsDialog();
    }

    public boolean showingArchivedCards() {
        return mLoyaltyCardListDisplayOptions.showingArchivedCards();
    }

    @NonNull
    @Override
    public LoyaltyCardListItemViewHolder onCreateViewHolder(@NonNull ViewGroup inputParent, int inputViewType) {
        LoyaltyCardLayoutBinding loyaltyCardLayoutBinding = LoyaltyCardLayoutBinding.inflate(
                LayoutInflater.from(inputParent.getContext()),
                inputParent,
                false
        );
        return new LoyaltyCardListItemViewHolder(loyaltyCardLayoutBinding, mListener);
    }

    public LoyaltyCard getCard(int position) {
        mCursor.moveToPosition(position);
        return LoyaltyCard.fromCursor(mContext, mCursor);
    }

    public void onBindViewHolder(LoyaltyCardListItemViewHolder inputHolder, Cursor inputCursor) {
        // Invisible until we want to show something more
        boolean showDivider = false;
        inputHolder.mDivider.setVisibility(View.GONE);

        LoyaltyCard loyaltyCard = LoyaltyCard.fromCursor(mContext, inputCursor);
        Thumbnail thumbnail = thumbnailCache.get(loyaltyCard.id);
        inputHolder.boundCardId = loyaltyCard.id;
        int token = ++inputHolder.thumbnailToken;
        renderThumbnail(inputHolder, loyaltyCard, thumbnail);
        if (thumbnail == null) requestThumbnail(inputHolder, loyaltyCard, token);
        showDivider = inputHolder.mStoreField.getVisibility() == View.VISIBLE;

        if (mLoyaltyCardListDisplayOptions.showingNote() && !loyaltyCard.note.isEmpty()) {
            showDivider = true;
            inputHolder.setNoteField(loyaltyCard.note);
        } else {
            inputHolder.setNoteField(null);
        }

        if (mLoyaltyCardListDisplayOptions.showingCardId() && !loyaltyCard.cardId.isEmpty()) {
            inputHolder.setExtraField(inputHolder.mCardIdField, loyaltyCard.cardId, null, showDivider);
        } else {
            inputHolder.setExtraField(inputHolder.mCardIdField, null, null, false);
        }

        if (mLoyaltyCardListDisplayOptions.showingBalance() && !loyaltyCard.balance.equals(new BigDecimal("0"))) {
            inputHolder.setExtraField(inputHolder.mBalanceField, Utils.formatBalance(mContext, loyaltyCard.balance, loyaltyCard.balanceType), null, showDivider);
        } else {
            inputHolder.setExtraField(inputHolder.mBalanceField, null, null, false);
        }

        if (mLoyaltyCardListDisplayOptions.showingValidity() && loyaltyCard.validFrom != null) {
            inputHolder.setExtraField(inputHolder.mValidFromField, DateFormat.getDateInstance(DateFormat.MEDIUM).format(loyaltyCard.validFrom), Utils.isNotYetValid(loyaltyCard.validFrom) ? Color.RED : null, showDivider);
        } else {
            inputHolder.setExtraField(inputHolder.mValidFromField, null, null, false);
        }

        if (mLoyaltyCardListDisplayOptions.showingValidity() && loyaltyCard.expiry != null) {
            inputHolder.setExtraField(inputHolder.mExpiryField, DateFormat.getDateInstance(DateFormat.MEDIUM).format(loyaltyCard.expiry), Utils.hasExpired(loyaltyCard.expiry) ? Color.RED : null, showDivider);
        } else {
            inputHolder.setExtraField(inputHolder.mExpiryField, null, null, false);
        }

        bindNearbyDistance(inputHolder, loyaltyCard.id);
        inputHolder.mCardIcon.setContentDescription(loyaltyCard.store);

        inputHolder.toggleCardStateIcon(loyaltyCard.starStatus != 0, loyaltyCard.archiveStatus != 0);

        inputHolder.itemView.setActivated(mSelectedItems.get(inputCursor.getPosition(), false));
        applyIconAnimation(inputHolder, inputCursor.getPosition());
        applyClickEvents(inputHolder, inputCursor.getPosition());

        // Force redraw to fix size not shrinking after data change
        inputHolder.mRow.requestLayout();
    }

    private void applyClickEvents(LoyaltyCardListItemViewHolder inputHolder, final int inputPosition) {
        inputHolder.mRow.setOnClickListener(inputView -> mListener.onRowClicked(inputPosition));

        inputHolder.mRow.setOnLongClickListener(inputView -> {
            mListener.onRowLongClicked(inputPosition);
            inputView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            return true;
        });
    }

    private boolean itemSelected(int inputPosition) {
        return mSelectedItems.get(inputPosition, false);
    }

    private void applyIconAnimation(LoyaltyCardListItemViewHolder inputHolder, int inputPosition) {
        if (itemSelected(inputPosition)) {
            inputHolder.mTickIcon.setVisibility(View.VISIBLE);
            if (mCurrentSelectedIndex == inputPosition) {
                resetCurrentIndex();
            }
        } else {
            inputHolder.mTickIcon.setVisibility(View.GONE);
            if ((mReverseAllAnimations && mAnimationItemsIndex.get(inputPosition, false)) || mCurrentSelectedIndex == inputPosition) {
                resetCurrentIndex();
            }
        }
    }

    public void toggleSelection(int inputPosition) {
        mCurrentSelectedIndex = inputPosition;
        if (mSelectedItems.get(inputPosition, false)) {
            mSelectedItems.delete(inputPosition);
            mAnimationItemsIndex.delete(inputPosition);
        } else {
            mSelectedItems.put(inputPosition, true);
            mAnimationItemsIndex.put(inputPosition, true);
        }
        notifyDataSetChanged();
    }

    public void clearSelections() {
        mReverseAllAnimations = true;
        mSelectedItems.clear();
        notifyDataSetChanged();
    }

    public int getSelectedItemCount() {
        return mSelectedItems.size();
    }

    public ArrayList<LoyaltyCard> getSelectedItems() {

        ArrayList<LoyaltyCard> result = new ArrayList<>();

        int i;
        for (i = 0; i < mSelectedItems.size(); i++) {
            mCursor.moveToPosition(mSelectedItems.keyAt(i));
            result.add(LoyaltyCard.fromCursor(mContext, mCursor));
        }

        return result;
    }

    private void resetCurrentIndex() {
        mCurrentSelectedIndex = -1;
    }

    public interface CardAdapterListener {
        void onRowClicked(int inputPosition);

        void onRowLongClicked(int inputPosition);
    }

    public class LoyaltyCardListItemViewHolder extends RecyclerView.ViewHolder {

        public TextView mCardText, mStoreField, mNoteField, mCardIdField, mBalanceField, mValidFromField, mExpiryField, mNearbyDistanceField;
        public ImageView mCardIcon, mTickIcon;
        public MaterialCardView mRow;
        public ConstraintLayout mStar, mArchived;
        public View mDivider;
        private int thumbnailToken;
        private int boundCardId = -1;

        protected LoyaltyCardListItemViewHolder(LoyaltyCardLayoutBinding loyaltyCardLayoutBinding, CardAdapterListener inputListener) {
            super(loyaltyCardLayoutBinding.getRoot());
            View inputView = loyaltyCardLayoutBinding.getRoot();
            mRow = loyaltyCardLayoutBinding.row;
            mDivider = loyaltyCardLayoutBinding.infoDivider;
            mStoreField = loyaltyCardLayoutBinding.store;
            mNearbyDistanceField = loyaltyCardLayoutBinding.nearbyDistance;
            mNoteField = loyaltyCardLayoutBinding.note;
            mCardIdField = loyaltyCardLayoutBinding.cardId;
            mBalanceField = loyaltyCardLayoutBinding.balance;
            mValidFromField = loyaltyCardLayoutBinding.validFrom;
            mExpiryField = loyaltyCardLayoutBinding.expiry;
            mCardIcon = loyaltyCardLayoutBinding.thumbnail;
            mCardText = loyaltyCardLayoutBinding.thumbnailText;
            mStar = loyaltyCardLayoutBinding.star;
            mArchived = loyaltyCardLayoutBinding.archivedIcon;
            mTickIcon = loyaltyCardLayoutBinding.selectedThumbnail;
            inputView.setOnLongClickListener(view -> {
                inputListener.onRowClicked(getAdapterPosition());
                inputView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                return true;
            });
        }

        private void setExtraField(TextView field, String text, Integer color, boolean showDivider) {
            // If text is null, hide the field
            // If iconColor is null, use the default text and icon color based on theme
            if (text == null) {
                field.setVisibility(View.GONE);
                field.requestLayout();
                return;
            }

            // Shown when there is a name and/or note and at least 1 extra field
            if (showDivider) {
                mDivider.setVisibility(View.VISIBLE);
            }

            field.setText(text);
            field.setTextColor(color != null ? color : MaterialColors.getColor(mContext, com.google.android.material.R.attr.colorSecondary, ContextCompat.getColor(mContext, mDarkModeEnabled ? R.color.md_theme_dark_secondary : R.color.md_theme_light_secondary)));
            field.setVisibility(View.VISIBLE);

            Drawable icon = field.getCompoundDrawables()[0];
            if (icon != null) {
                icon.mutate();
                field.setCompoundDrawablesRelative(icon, null, null, null);

                if (color != null) {
                    icon.setColorFilter(BlendModeColorFilterCompat.createBlendModeColorFilterCompat(color, BlendModeCompat.SRC_ATOP));
                } else {
                    icon.setColorFilter(BlendModeColorFilterCompat.createBlendModeColorFilterCompat(mDarkModeEnabled ? Color.WHITE : Color.BLACK, BlendModeCompat.SRC_ATOP));
                }
            }

            field.requestLayout();
        }

        public void setStoreField(String text) {
            if (text == null) {
                mStoreField.setVisibility(View.GONE);
            } else {
                mStoreField.setVisibility(View.VISIBLE);
                mStoreField.setText(text);
            }
            mStoreField.requestLayout();
        }

        public void setNoteField(String text) {
            if (text == null) {
                mNoteField.setVisibility(View.GONE);
            } else {
                mNoteField.setVisibility(View.VISIBLE);
                mNoteField.setText(text);
            }
            mNoteField.requestLayout();
        }

        public void toggleCardStateIcon(boolean enableStar, boolean enableArchive) {
            if (enableStar) {
                mStar.setVisibility(View.VISIBLE);
            } else{
                mStar.setVisibility(View.GONE);
            }

            if (enableArchive) {
                mArchived.setVisibility(View.VISIBLE);
            } else{
                mArchived.setVisibility(View.GONE);
            }
        }
    }
}
