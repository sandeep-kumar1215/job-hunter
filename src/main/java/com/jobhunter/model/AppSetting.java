package com.jobhunter.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Small key/value settings (Telegram bot token, its owner chat, last update offset, ...). */
@Entity
@Table(name = "app_setting")
public class AppSetting {

    @Id
    @Column(name = "setting_name", length = 80)
    private String name;

    // "value" is a reserved word in H2, so the column has its own name
    @Column(name = "setting_value", length = 2000)
    private String value;

    public AppSetting() {}

    public AppSetting(String name, String value) {
        this.name = name;
        this.value = value;
    }

    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getValue() { return value; }
    public void setValue(String v) { this.value = v; }
}
