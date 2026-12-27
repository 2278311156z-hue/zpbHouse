package io.zpb.house;

import java.sql.SQLException;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
record HouseApi(HouseStore store, HouseAlbum album) {
    record Order(List<Long> ids) {}

    @GetMapping("/houses")
    List<HouseStore.View> list(@RequestParam(defaultValue = "false") boolean deleted) throws SQLException {
        return store.list(deleted);
    }

    @GetMapping("/houses/{id}")
    HouseStore.View get(@PathVariable long id) throws SQLException {
        return store.get(id);
    }

    @PostMapping("/houses")
    HouseStore.View create(@RequestBody HouseForm form) throws SQLException {
        return store.save(null, form);
    }

    @PutMapping("/houses/{id}")
    HouseStore.View update(@PathVariable long id, @RequestBody HouseForm form) throws SQLException {
        return store.save(id, form);
    }

    @DeleteMapping("/houses/{id}")
    void remove(@PathVariable long id) throws SQLException {
        store.toggleDeleted(id, false);
    }

    @PostMapping("/houses/{id}/restore")
    void restore(@PathVariable long id) throws SQLException {
        store.toggleDeleted(id, true);
    }

    @PostMapping("/houses/{id}/follows")
    void addFollow(@PathVariable long id, @RequestBody HouseStore.FollowInput form) throws SQLException {
        store.addFollow(id, form);
    }

    @PostMapping("/follows/{id}/done")
    void finish(@PathVariable long id) throws SQLException {
        store.finishFollow(id);
    }

    @PostMapping(value = "/houses/{id}/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    void upload(
            @PathVariable long id,
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "室内图") String category)
            throws SQLException {
        album.add(id, file, category);
    }

    @GetMapping("/photos/{id}")
    ResponseEntity<byte[]> photo(@PathVariable long id, @RequestParam(defaultValue = "false") boolean thumb)
            throws SQLException {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_JPEG)
                .body(album.read(id, thumb));
    }

    @DeleteMapping("/photos/{id}")
    void removePhoto(@PathVariable long id) throws SQLException {
        album.remove(id);
    }

    @PostMapping("/photos/{id}/cover")
    void setCover(@PathVariable long id) throws SQLException {
        album.cover(id);
    }

    @PostMapping("/houses/{id}/order")
    void order(@PathVariable long id, @RequestBody Order order) throws SQLException {
        album.order(id, order.ids());
    }
}
