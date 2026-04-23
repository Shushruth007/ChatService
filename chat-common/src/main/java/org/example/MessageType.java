package org.example;

import com.google.gson.annotations.SerializedName;

public enum MessageType {
    @SerializedName("TEXT")  TEXT,
    @SerializedName("JOIN")  JOIN,
    @SerializedName("LEAVE") LEAVE
}
