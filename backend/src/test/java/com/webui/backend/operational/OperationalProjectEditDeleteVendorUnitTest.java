package com.webui.backend.operational;

import com.webui.backend.dto.operational.OperationalProjectDto.*;
import com.webui.backend.model.*;
import com.webui.backend.repository.*;
import com.webui.backend.service.OperationalProjectService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class OperationalProjectEditDeleteVendorUnitTest {

    @Mock private OperationalProjectRepository projectRepository;
    @Mock private ProjectVendorAssignmentRepository vendorAssignmentRepository;
    @Mock private ProjectPhaseRepository phaseRepository;
    @Mock private ProjectMilestoneRepository milestoneRepository;
    @Mock private ProjectTaskRepository taskRepository;
    @Mock private ClientRepository clientRepository;
    @Mock private VendorRepository vendorRepository;
    @Mock private UserRepository userRepository;
    @Mock private AuditEventRepository auditEventRepository;
    @Mock private DocumentRepository documentRepository;
    @Mock private SiteUpdateRepository siteUpdateRepository;

    @InjectMocks
    private OperationalProjectService projectService;

    private UUID projectId;
    private UUID clientAId;
    private UUID clientBId;
    private UUID vendorAId;
    private UUID vendorBId;
    private Authentication authAdmin;
    private Authentication authClient;

    @BeforeEach
    void setUp() {
        projectId = UUID.randomUUID();
        clientAId = UUID.randomUUID();
        clientBId = UUID.randomUUID();
        vendorAId = UUID.randomUUID();
        vendorBId = UUID.randomUUID();

        authAdmin = new UsernamePasswordAuthenticationToken(
                "admin_mandar", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        authClient = new UsernamePasswordAuthenticationToken(
                "client_user", null, List.of(new SimpleGrantedAuthority("ROLE_CLIENT")));
    }

    @Test
    void testUpdateProjectUpdatesClientStatusAndSiteAddress() {
        OperationalProjectEntity project = OperationalProjectEntity.builder()
                .id(projectId)
                .projectReference("OPR-2026-1001")
                .name("Initial Name")
                .projectType("RESIDENTIAL_ARCHITECTURE")
                .clientId(clientAId)
                .status("PLANNING")
                .build();

        ClientEntity clientB = ClientEntity.builder()
                .id(clientBId)
                .clientReference("CLI-B")
                .fullName("Client Beta")
                .status("ACTIVE")
                .build();

        UserEntity adminUser = UserEntity.builder()
                .username("admin_mandar")
                .role("ROLE_ADMIN")
                .build();

        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        when(clientRepository.findById(clientBId)).thenReturn(Optional.of(clientB));
        when(projectRepository.save(any(OperationalProjectEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(phaseRepository.findByProjectIdOrderBySequenceOrderAsc(projectId)).thenReturn(List.of());
        when(milestoneRepository.findByProjectIdOrderByDueDateAsc(projectId)).thenReturn(List.of());
        when(vendorAssignmentRepository.findByProjectId(projectId)).thenReturn(List.of());
        when(vendorRepository.findAllById(any())).thenReturn(List.of());
        when(userRepository.findByUsername("admin_mandar")).thenReturn(Optional.of(adminUser));
        when(taskRepository.findByProjectIdOrderByDueDateAsc(projectId)).thenReturn(List.of());

        OperationalProjectResponse res = projectService.updateProject(
                projectId,
                UpdateOperationalProjectRequest.builder()
                        .name("Updated Residence")
                        .clientId(clientBId)
                        .status("IN_PROGRESS")
                        .siteAddress("Nagpur Civil Lines")
                        .build(),
                authAdmin);

        assertEquals("Updated Residence", res.getName());
        assertEquals(clientBId, res.getClientId());
        assertEquals("IN_PROGRESS", res.getStatus());
        assertEquals("Nagpur Civil Lines", res.getSiteAddress());
        verify(auditEventRepository).save(any(AuditEventEntity.class));
    }

    @Test
    void testDeleteProjectUnlinksDocumentsAndCleansChildEntities() {
        OperationalProjectEntity project = OperationalProjectEntity.builder()
                .id(projectId)
                .projectReference("OPR-2026-1002")
                .name("Disposable Studio Project")
                .projectType("LANDSCAPE_DESIGN")
                .clientId(clientAId)
                .status("PLANNING")
                .build();

        DocumentEntity linkedDoc = DocumentEntity.builder()
                .id(UUID.randomUUID())
                .documentReference("DOC-01")
                .title("Site Plan")
                .projectId(projectId)
                .build();

        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        when(documentRepository.findByProjectId(projectId)).thenReturn(List.of(linkedDoc));
        when(siteUpdateRepository.findByProjectIdOrderByCreatedAtDesc(projectId)).thenReturn(List.of());
        when(taskRepository.findByProjectIdOrderByDueDateAsc(projectId)).thenReturn(List.of());
        when(milestoneRepository.findByProjectIdOrderByDueDateAsc(projectId)).thenReturn(List.of());
        when(phaseRepository.findByProjectIdOrderBySequenceOrderAsc(projectId)).thenReturn(List.of());
        when(vendorAssignmentRepository.findByProjectId(projectId)).thenReturn(List.of());

        projectService.deleteProject(projectId, authAdmin);

        assertNull(linkedDoc.getProjectId());
        verify(documentRepository).saveAll(List.of(linkedDoc));
        verify(projectRepository).delete(project);
        verify(auditEventRepository).save(any(AuditEventEntity.class));

        assertThrows(AccessDeniedException.class, () -> projectService.deleteProject(projectId, authClient));
    }

    @Test
    void testUpdateAndRemoveVendorAssignment() {
        OperationalProjectEntity project = OperationalProjectEntity.builder()
                .id(projectId)
                .projectReference("OPR-2026-1003")
                .name("Villa Courtyard")
                .projectType("TURNKEY_EXECUTION")
                .clientId(clientAId)
                .status("IN_PROGRESS")
                .build();

        ProjectVendorAssignmentEntity assignment = ProjectVendorAssignmentEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .vendorId(vendorAId)
                .scopeOfWork("Carpentry")
                .contractAmount(new BigDecimal("100000"))
                .status("ACTIVE")
                .assignedBy("admin_mandar")
                .build();

        VendorEntity vendorB = VendorEntity.builder()
                .id(vendorBId)
                .vendorReference("VEN-B")
                .businessName("Stone Craftsmen")
                .category("MASONRY")
                .status("ACTIVE")
                .build();

        UserEntity adminUser = UserEntity.builder()
                .username("admin_mandar")
                .role("ROLE_ADMIN")
                .build();

        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        when(vendorAssignmentRepository.findByProjectIdAndVendorId(projectId, vendorAId)).thenReturn(Optional.of(assignment));
        when(vendorRepository.findById(vendorBId)).thenReturn(Optional.of(vendorB));
        when(vendorAssignmentRepository.existsByProjectIdAndVendorId(projectId, vendorBId)).thenReturn(false);
        when(vendorAssignmentRepository.save(any(ProjectVendorAssignmentEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findByUsername("admin_mandar")).thenReturn(Optional.of(adminUser));

        VendorAssignmentResponse updated = projectService.updateVendorAssignment(
                projectId,
                vendorAId,
                UpdateVendorAssignmentRequest.builder()
                        .vendorId(vendorBId)
                        .scopeOfWork("Granite Cladding")
                        .contractAmount(new BigDecimal("220000"))
                        .status("COMPLETED")
                        .notes("Revised scope & vendor")
                        .build(),
                authAdmin);

        assertEquals(vendorBId, updated.getVendorId());
        assertEquals("Granite Cladding", updated.getScopeOfWork());
        assertEquals("COMPLETED", updated.getStatus());
        assertNotNull(updated.getCompletedAt());
        assertEquals(0, new BigDecimal("220000").compareTo(updated.getContractAmount()));

        when(vendorAssignmentRepository.findByProjectIdAndVendorId(projectId, vendorBId)).thenReturn(Optional.of(assignment));
        when(taskRepository.findByProjectIdAndAssignedVendorIdOrderByDueDateAsc(projectId, vendorBId)).thenReturn(List.of());

        projectService.removeVendorAssignment(projectId, vendorBId, authAdmin);
        verify(vendorAssignmentRepository).delete(assignment);
        verify(auditEventRepository, times(2)).save(any(AuditEventEntity.class));
    }
}
