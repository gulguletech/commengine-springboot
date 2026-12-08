package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One row (id = 1): app-wide settings the admin panel controls. Created automatically (ddl-auto: update). */
@Entity
@Table(name = "app_config")
@Getter
@Setter
@NoArgsConstructor
public class AppConfig {

    @Id
    private Integer id = 1;

    /** Android builds with a versionCode below this are forced to update. 1 = nobody is forced. */
    @Column(name = "min_android_version_code", nullable = false)
    private int minAndroidVersionCode = 1;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
