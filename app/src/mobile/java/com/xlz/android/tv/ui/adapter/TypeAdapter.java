package com.xlz.android.tv.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.xlz.android.tv.R;
import com.xlz.android.tv.bean.Class;
import com.xlz.android.tv.bean.Result;
import com.google.android.material.textview.MaterialTextView;

import com.xlz.android.tv.databinding.AdapterTypeBinding;
import com.xlz.android.tv.databinding.AdapterTypePanelBinding;
import com.xlz.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

public class TypeAdapter extends RecyclerView.Adapter<TypeAdapter.ViewHolder> {

    private final OnClickListener listener;
    private final List<Class> mItems;
    private final boolean panel;

    public TypeAdapter(OnClickListener listener) {
        this(listener, false);
    }

    // Panel items use an equal-width grid cell layout so every chip in
    // the expanded category panel lines up in neat rows and columns,
    // instead of wrap-content chips of varying width packed by flexbox.
    public TypeAdapter(OnClickListener listener, boolean panel) {
        this.listener = listener;
        this.panel = panel;
        this.mItems = new ArrayList<>();
    }

    public interface OnClickListener {

        void onItemClick(int position, Class item);
    }

    private Class home() {
        Class type = new Class();
        type.setTypeName(ResUtil.getString(R.string.vod_home));
        type.setTypeId("home");
        return type;
    }

    public void clear() {
        mItems.clear();
        notifyDataSetChanged();
    }

    public void addAll(Result result) {
        mItems.addAll(result.getTypes());
        if (!result.getList().isEmpty()) mItems.add(0, home());
        if (!mItems.isEmpty()) mItems.get(0).setSelected(true);
        notifyDataSetChanged();
    }

    public void setSelected(int position) {
        for (Class item : mItems) item.setSelected(false);
        mItems.get(position).setSelected(true);
        notifyItemRangeChanged(0, mItems.size());
    }

    public Class get(int position) {
        return mItems.get(position);
    }

    @Override
    public int getItemCount() {
        return mItems.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (panel) return new ViewHolder(AdapterTypePanelBinding.inflate(inflater, parent, false).text);
        return new ViewHolder(AdapterTypeBinding.inflate(inflater, parent, false).text);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Class item = mItems.get(position);
        holder.text.setText(item.getTypeName());
        holder.text.setSelected(item.isSelected());
        holder.text.setOnClickListener(v -> listener.onItemClick(position, item));
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final MaterialTextView text;

        ViewHolder(@NonNull MaterialTextView text) {
            super(text);
            this.text = text;
        }
    }
}