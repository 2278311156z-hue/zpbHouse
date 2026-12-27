package io.zpb.house.controller;

import io.zpb.house.model.HouseForm;
import io.zpb.house.model.dto.FollowInput;
import io.zpb.house.model.dto.PhotoOrder;
import io.zpb.house.model.vo.HouseViews;
import io.zpb.house.service.HouseAlbum;
import io.zpb.house.service.HouseService;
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
public record HouseController(HouseService store, HouseAlbum album) {

    @GetMapping("/houses")
    public List<HouseViews.View> list(@RequestParam(defaultValue = "false") boolean deleted) throws SQLException {
        return store.list(deleted);
    }

    @GetMapping("/houses/{id}")
    public HouseViews.View get(@PathVariable long id) throws SQLException {
        return store.get(id);
    }

    @PostMapping("/houses")
    public HouseViews.View create(@RequestBody HouseForm form) throws SQLException {
        return store.save(null, form);
    }

    @PutMapping("/houses/{id}")
    public HouseViews.View update(@PathVariable long id, @RequestBody HouseForm form) throws SQLException {
        return store.save(id, form);
    }

    @DeleteMapping("/houses/{id}")
    public void remove(@PathVariable long id) throws SQLException {
        store.toggleDeleted(id, false);
    }

    @PostMapping("/houses/{id}/restore")
    public void restore(@PathVariable long id) throws SQLException {
        store.toggleDeleted(id, true);
    }

    @PostMapping("/houses/{id}/follows")
    public void addFollow(@PathVariable long id, @RequestBody FollowInput form) throws SQLException {
        store.addFollow(id, form);
    }

    @PostMapping("/follows/{id}/done")
    public void finish(@PathVariable long id) throws SQLException {
        store.finishFollow(id);
    }

    @PostMapping(value = "/houses/{id}/photos", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public void upload(
            @PathVariable long id,
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "室内图") String category)
            throws SQLException {
        album.add(id, file, category);
    }

    @GetMapping("/photos/{id}")
    public ResponseEntity<byte[]> photo(@PathVariable long id, @RequestParam(defaultValue = "false") boolean thumb)
            throws SQLException {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_JPEG)
                .body(album.read(id, thumb));
    }

    @DeleteMapping("/photos/{id}")
    public void removePhoto(@PathVariable long id) throws SQLException {
        album.remove(id);
    }

    @PostMapping("/photos/{id}/cover")
    public void setCover(@PathVariable long id) throws SQLException {
        album.cover(id);
    }

    @PostMapping("/houses/{id}/order")
    public void order(@PathVariable long id, @RequestBody PhotoOrder order) throws SQLException {
        album.order(id, order.ids());
    }
}
