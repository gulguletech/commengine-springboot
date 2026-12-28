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

    /** App-wide background picture set in the admin panel; null = plain dark background. */
    @Column(name = "app_background_url", length = 500)
    private String appBackgroundUrl;

    @Column(name = "app_background_public_id", length = 200)
    private String appBackgroundPublicId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
