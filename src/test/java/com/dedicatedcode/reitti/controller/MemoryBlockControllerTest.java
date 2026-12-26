package com.dedicatedcode.reitti.controller;

import com.dedicatedcode.reitti.IntegrationTest;
import com.dedicatedcode.reitti.TestingService;
import com.dedicatedcode.reitti.model.geo.ProcessedVisit;
import com.dedicatedcode.reitti.model.geo.Trip;
import com.dedicatedcode.reitti.model.memory.BlockType;
import com.dedicatedcode.reitti.model.memory.HeaderType;
import com.dedicatedcode.reitti.model.memory.Memory;
import com.dedicatedcode.reitti.model.memory.MemoryBlock;
import com.dedicatedcode.reitti.model.memory.MemoryBlockImageGallery;
import com.dedicatedcode.reitti.model.memory.MemoryClusterBlock;
import com.dedicatedcode.reitti.model.security.MagicLinkAccessLevel;
import com.dedicatedcode.reitti.model.security.MagicLinkResourceType;
import com.dedicatedcode.reitti.model.security.TokenUser;
import com.dedicatedcode.reitti.model.security.User;
import com.dedicatedcode.reitti.repository.MemoryBlockJdbcService;
import com.dedicatedcode.reitti.repository.MemoryJdbcService;
import com.dedicatedcode.reitti.service.MemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class MemoryBlockControllerTest {

    private static final Instant MEMORY_START = Instant.parse("2024-01-01T00:00:00Z");
    private static final Instant MEMORY_END = Instant.parse("2024-01-07T00:00:00Z");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private TestingService testingService;
    @Autowired
    private MemoryJdbcService memoryJdbcService;
    @Autowired
    private MemoryBlockJdbcService memoryBlockJdbcService;
    @Autowired
    private MemoryService memoryService;

    private User owner;
    private Memory grantedMemory;
    private Memory otherMemory;
    private MemoryBlock grantedBlock;
    private MemoryBlock otherBlock;

    @BeforeEach
    void setUp() {
        owner = testingService.randomUser();
        grantedMemory = createMemory("Granted memory");
        otherMemory = createMemory("Other memory");
        grantedBlock = createTextBlock(grantedMemory);
        otherBlock = createTextBlock(otherMemory);
    }

    @Test
    void memoryEditLinkCanViewAndEditItsOwnMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);

        mockMvc.perform(get("/memories/{memoryId}/blocks/{blockId}/view", grantedMemory.getId(), grantedBlock.getId())
                                .with(link))
                .andExpect(status().isOk());

        mockMvc.perform(post("/memories/{memoryId}/blocks/text", grantedMemory.getId())
                                .param("headline", "Shared headline")
                                .param("content", "Shared content")
                                .with(csrf())
                                .with(link))
                .andExpect(status().isOk());
    }

    @Test
    void memoryEditLinkCannotReadBlocksOfAnotherMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);

        mockMvc.perform(get("/memories/{memoryId}/blocks/{blockId}/view", otherMemory.getId(), otherBlock.getId())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/memories/{memoryId}/blocks/immich-photos", otherMemory.getId())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/memories/{memoryId}/blocks/select-type", otherMemory.getId())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/memories/{memoryId}/blocks/new", otherMemory.getId())
                                .param("type", "VISIT_CLUSTER")
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/memories/{memoryId}/blocks/new", otherMemory.getId())
                                .param("type", "TRIP_CLUSTER")
                                .with(link))
                .andExpect(status().isNotFound());
    }

    @Test
    void memoryEditLinkCannotModifyBlocksOfAnotherMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);

        mockMvc.perform(post("/memories/{memoryId}/blocks/text", otherMemory.getId())
                                .param("headline", "Injected headline")
                                .param("content", "Injected content")
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());
        assertEquals(1, memoryBlockJdbcService.findByMemoryId(owner, otherMemory.getId()).size());

        mockMvc.perform(post("/memories/{memoryId}/blocks/reorder", otherMemory.getId())
                                .param("blockIds", otherBlock.getId().toString())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/memories/{memoryId}/blocks/{blockId}/edit", otherMemory.getId(), otherBlock.getId())
                                .with(link))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/memories/{memoryId}/blocks/{blockId}", otherMemory.getId(), otherBlock.getId())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());
        assertTrue(memoryBlockJdbcService.findById(owner, otherBlock.getId()).isPresent());
    }

    @Test
    void memoryEditLinkCannotReachForeignBlocksThroughItsOwnMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);
        MemoryBlock otherGallery = memoryService.addBlock(owner, otherMemory.getId(), -1, BlockType.IMAGE_GALLERY);
        memoryService.addImageGalleryBlock(owner, otherGallery.getId(), List.of(new MemoryBlockImageGallery.GalleryImage("/original.jpg", null, "upload", null)));
        ProcessedVisit visit = createVisit("2024-01-02T10:00:00Z", "2024-01-02T11:00:00Z");
        MemoryClusterBlock otherCluster = memoryService.createClusterBlock(owner, otherMemory, "Original", -1, BlockType.CLUSTER_VISIT, List.of(visit.getId()));

        mockMvc.perform(get("/memories/{memoryId}/blocks/{blockId}/view", grantedMemory.getId(), otherBlock.getId())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/memories/{memoryId}/blocks/reorder", grantedMemory.getId())
                                .param("blockIds", grantedBlock.getId().toString(), otherBlock.getId().toString())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/text", grantedMemory.getId(), otherBlock.getId())
                                .param("headline", "Injected headline")
                                .param("content", "Injected content")
                                .with(csrf())
                                .with(link))
                .andExpect(status().isNotFound());
        assertEquals("Headline", memoryService.getTextBlock(owner, otherBlock.getId()).orElseThrow().getHeadline());

        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/image-gallery", grantedMemory.getId(), otherGallery.getId())
                                .param("uploadedUrls", "/injected.jpg")
                                .with(csrf())
                                .with(link))
                .andExpect(status().isNotFound());
        assertEquals("/original.jpg", memoryService.getImagesForBlock(owner, otherGallery.getId()).getImages().getFirst().getImageUrl());

        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/cluster", grantedMemory.getId(), otherCluster.getBlockId())
                                .param("selectedParts", "v-id:" + visit.getId())
                                .param("title", "Injected title")
                                .with(csrf())
                                .with(link))
                .andExpect(status().isNotFound());
        assertEquals("Original", memoryService.getClusterBlock(owner, otherCluster.getBlockId()).orElseThrow().getTitle());

        mockMvc.perform(get("/memories/{memoryId}/blocks/{blockId}/edit", grantedMemory.getId(), otherBlock.getId())
                                .with(link))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/memories/{memoryId}/blocks/{blockId}", grantedMemory.getId(), otherBlock.getId())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isNotFound());
        assertTrue(memoryBlockJdbcService.findById(owner, otherBlock.getId()).isPresent());
    }

    @Test
    void memoryEditLinkCannotAddVisitsOrTripsOutsideItsMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);
        ProcessedVisit inside = createVisit("2024-01-02T10:00:00Z", "2024-01-02T11:00:00Z");
        ProcessedVisit insideNext = createVisit("2024-01-02T12:00:00Z", "2024-01-02T13:00:00Z");
        Trip insideTrip = testingService.createTrip(owner, inside, insideNext);
        ProcessedVisit outside = createVisit("2024-03-01T10:00:00Z", "2024-03-01T11:00:00Z");
        ProcessedVisit outsideNext = createVisit("2024-03-01T12:00:00Z", "2024-03-01T13:00:00Z");
        Trip outsideTrip = testingService.createTrip(owner, outside, outsideNext);
        MemoryClusterBlock visitCluster = memoryService.createClusterBlock(owner, grantedMemory, "Visits", -1, BlockType.CLUSTER_VISIT, List.of(inside.getId()));
        MemoryClusterBlock tripCluster = memoryService.createClusterBlock(owner, grantedMemory, "Trips", -1, BlockType.CLUSTER_TRIP, List.of(insideTrip.getId()));
        int blocks = memoryBlockJdbcService.findByMemoryId(owner, grantedMemory.getId()).size();

        mockMvc.perform(post("/memories/{memoryId}/blocks/cluster", grantedMemory.getId())
                                .param("type", "CLUSTER_VISIT")
                                .param("selectedParts", inside.getId().toString(), outside.getId().toString())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/memories/{memoryId}/blocks/cluster", grantedMemory.getId())
                                .param("type", "CLUSTER_TRIP")
                                .param("selectedParts", outsideTrip.getId().toString())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());
        assertEquals(blocks, memoryBlockJdbcService.findByMemoryId(owner, grantedMemory.getId()).size());

        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/cluster", grantedMemory.getId(), visitCluster.getBlockId())
                                .param("selectedParts", "v-id:" + outside.getId(), "v-id:" + inside.getId())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());
        assertEquals(1, memoryService.getClusterBlock(owner, visitCluster.getBlockId()).orElseThrow().getPartIds().size());

        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/cluster", grantedMemory.getId(), tripCluster.getBlockId())
                                .param("selectedParts", "t-id:" + outsideTrip.getId(), "t-id:" + insideTrip.getId())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isForbidden());
        assertEquals(1, memoryService.getClusterBlock(owner, tripCluster.getBlockId()).orElseThrow().getPartIds().size());
    }

    @Test
    void memoryEditLinkCanAddAndUpdateVisitsWithinItsMemory() throws Exception {
        RequestPostProcessor link = memoryLink(grantedMemory, MagicLinkAccessLevel.MEMORY_EDIT_ACCESS);
        ProcessedVisit first = createVisit("2024-01-02T10:00:00Z", "2024-01-02T11:00:00Z");
        ProcessedVisit second = createVisit("2024-01-03T10:00:00Z", "2024-01-03T11:00:00Z");

        mockMvc.perform(post("/memories/{memoryId}/blocks/cluster", grantedMemory.getId())
                                .param("type", "CLUSTER_VISIT")
                                .param("selectedParts", first.getId().toString())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isOk());

        MemoryBlock created = memoryBlockJdbcService.findByMemoryId(owner, grantedMemory.getId()).getLast();
        Long keptPart = memoryService.getClusterBlock(owner, created.getId()).orElseThrow().getPartIds().getFirst();
        mockMvc.perform(post("/memories/{memoryId}/blocks/{blockId}/cluster", grantedMemory.getId(), created.getId())
                                .param("selectedParts", "m-id:" + keptPart, "v-id:" + second.getId())
                                .with(csrf())
                                .with(link))
                .andExpect(status().isOk());
        assertEquals(2, memoryService.getClusterBlock(owner, created.getId()).orElseThrow().getPartIds().size());
    }

    private Memory createMemory(String title) {
        return memoryJdbcService.create(owner, new Memory(title, "", MEMORY_START, MEMORY_END, HeaderType.MAP, null));
    }

    private ProcessedVisit createVisit(String start, String end) {
        return testingService.createVisit(owner, testingService.newSignificantPlace(owner), Instant.parse(start), Instant.parse(end));
    }

    private MemoryBlock createTextBlock(Memory memory) {
        MemoryBlock block = memoryBlockJdbcService.create(owner, new MemoryBlock(memory.getId(), BlockType.TEXT, 0));
        memoryService.addTextBlock(owner, block.getId(), "Headline", "Content");
        return block;
    }

    private RequestPostProcessor memoryLink(Memory memory, MagicLinkAccessLevel level) {
        TokenUser tokenUser = new TokenUser(owner, "test-token", MagicLinkResourceType.MEMORY, memory.getId(),
                                            List.of(level.asAuthority().getAuthority()));
        return authentication(new UsernamePasswordAuthenticationToken(tokenUser, null, tokenUser.getAuthorities()));
    }
}
