//! GameBooster native frame interpolation engine.
//!
//! Rust + Vulkan (ash) engine that receives captured game frames from the
//! Kotlin layer, estimates per-pixel motion (Lucas-Kanade style optical flow in
//! a fragment shader) and renders interpolated frames directly to an Android
//! Surface (`ANativeWindow`) through a Vulkan swapchain.
//!
//! Only `libvulkan.so` and `libandroid.so` are loaded at runtime via dlopen, so
//! the crate compiles with a plain Termux clang toolchain (no NDK needed).

use std::ffi::{c_char, c_void};
use std::sync::Mutex;

use ash::{vk, Device, Entry, Instance};
use jni::objects::{JByteBuffer, JObject};
use jni::sys::{jfloat, jint, jlong, jlongArray, jobject, jstring, JNIEnv as RawJNIEnv};
use jni::JNIEnv;

const VERT_SPV: &[u8] = include_bytes!("../shaders/fullscreen.vert.spv");
const FRAG_SPV: &[u8] = include_bytes!("../shaders/interp.frag.spv");

const RTLD_NOW: i32 = 2;

extern "C" {
    fn dlopen(filename: *const c_char, flag: i32) -> *mut c_void;
    fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    fn dlerror() -> *const c_char;
}

fn load_symbol(handle: *mut c_void, name: &[u8]) -> *mut c_void {
    unsafe { dlsym(handle, name.as_ptr() as *const c_char) }
}

type FnAnwFromSurface =
    unsafe extern "C" fn(env: *mut RawJNIEnv, surface: jobject) -> *mut c_void;

unsafe fn anative_window_from_surface(env: *mut RawJNIEnv, surface: jobject) -> *mut c_void {
    let lib = dlopen(b"libandroid.so\0".as_ptr() as *const c_char, RTLD_NOW);
    if lib.is_null() {
        return std::ptr::null_mut();
    }
    let sym = load_symbol(lib, b"ANativeWindow_fromSurface\0");
    if sym.is_null() {
        return std::ptr::null_mut();
    }
    let f: FnAnwFromSurface = std::mem::transmute(sym);
    f(env, surface)
}

unsafe fn anative_window_release(window: *mut c_void) {
    let lib = dlopen(b"libandroid.so\0".as_ptr() as *const c_char, RTLD_NOW);
    if lib.is_null() || window.is_null() {
        return;
    }
    let sym = load_symbol(lib, b"ANativeWindow_release\0");
    if sym.is_null() {
        return;
    }
    let f: unsafe extern "C" fn(*mut c_void) = std::mem::transmute(sym);
    f(window);
}

struct Tex {
    image: vk::Image,
    view: vk::ImageView,
    memory: vk::DeviceMemory,
}

struct FrameGen {
    device: Device,
    surface_loader: ash::khr::surface::Instance,
    surface: vk::SurfaceKHR,
    swapchain_loader: ash::khr::swapchain::Device,
    queue: vk::Queue,
    swapchain: vk::SwapchainKHR,
    swapchain_views: Vec<vk::ImageView>,
    extent: vk::Extent2D,
    render_pass: vk::RenderPass,
    framebuffers: Vec<vk::Framebuffer>,
    pipeline_layout: vk::PipelineLayout,
    pipeline: vk::Pipeline,
    sampler: vk::Sampler,
    descriptor_layout: vk::DescriptorSetLayout,
    descriptor_pool: vk::DescriptorPool,
    descriptor_sets: Vec<vk::DescriptorSet>,
    tex_extent: vk::Extent2D,
    tex_prev: Tex,
    tex_curr: Tex,
    staging_buffer: vk::Buffer,
    staging_memory: vk::DeviceMemory,
    staging_ptr: *mut u8,
    stamp_buffer: vk::Buffer,
    stamp_memory: vk::DeviceMemory,
    command_pool: vk::CommandPool,
    cmd_upload: vk::CommandBuffer,
    cmd_render: vk::CommandBuffer,
    upload_fence: vk::Fence,
    render_fence: vk::Fence,
    image_available: vk::Semaphore,
    render_finished: Vec<vk::Semaphore>,
    has_prev: bool,
    generated_frames: u64,
    uploaded_frames: u64,
    /// Kept alive so the Vulkan instance outlives all loaded function pointers.
    _entry: Entry,
    _instance: Instance,
    _physical_device: vk::PhysicalDevice,
    _anw: *mut c_void,
}

unsafe impl Send for FrameGen {}

fn find_memory_type(
    props: &vk::PhysicalDeviceMemoryProperties,
    type_bits: u32,
    flags: vk::MemoryPropertyFlags,
    not_flags: vk::MemoryPropertyFlags,
) -> Option<u32> {
    for i in 0..props.memory_type_count {
        let idx = 1u32 << i;
        if (type_bits & idx) == 0 {
            continue;
        }
        let f = props.memory_types[i as usize].property_flags;
        if f.contains(flags) && !f.intersects(not_flags) {
            return Some(i);
        }
    }
    for i in 0..props.memory_type_count {
        let idx = 1u32 << i;
        if (type_bits & idx) == 0 {
            continue;
        }
        let f = props.memory_types[i as usize].property_flags;
        if f.contains(flags) {
            return Some(i);
        }
    }
    None
}

unsafe fn spv_words(bytes: &'static [u8]) -> Result<&'static [u32], String> {
    if bytes.len() % 4 != 0 {
        return Err("shader bytecode is not aligned".into());
    }
    Ok(std::slice::from_raw_parts(
        bytes.as_ptr() as *const u32,
        bytes.len() / 4,
    ))
}

unsafe fn create_image_and_view(
    device: &Device,
    props: &vk::PhysicalDeviceMemoryProperties,
    format: vk::Format,
    extent: vk::Extent2D,
    usage: vk::ImageUsageFlags,
) -> Result<(vk::Image, vk::ImageView, vk::DeviceMemory), String> {
    let image = device
        .create_image(
            &vk::ImageCreateInfo::default()
                .image_type(vk::ImageType::TYPE_2D)
                .format(format)
                .extent(vk::Extent3D {
                    width: extent.width,
                    height: extent.height,
                    depth: 1,
                })
                .mip_levels(1)
                .array_layers(1)
                .samples(vk::SampleCountFlags::TYPE_1)
                .tiling(vk::ImageTiling::OPTIMAL)
                .usage(usage)
                .sharing_mode(vk::SharingMode::EXCLUSIVE)
                .initial_layout(vk::ImageLayout::UNDEFINED),
            None,
        )
        .map_err(|e| format!("create_image: {e:?}"))?;
    let req = device.get_image_memory_requirements(image);
    let mem_type = find_memory_type(
        props,
        req.memory_type_bits,
        vk::MemoryPropertyFlags::DEVICE_LOCAL,
        vk::MemoryPropertyFlags::empty(),
    )
    .ok_or_else(|| "no device-local memory type".to_string())?;
    let memory = device
        .allocate_memory(
            &vk::MemoryAllocateInfo::default()
                .allocation_size(req.size)
                .memory_type_index(mem_type),
            None,
        )
        .map_err(|e| format!("allocate_memory(image): {e:?}"))?;
    device
        .bind_image_memory(image, memory, 0)
        .map_err(|e| format!("bind_image_memory: {e:?}"))?;
    let view = device
        .create_image_view(
            &vk::ImageViewCreateInfo::default()
                .image(image)
                .view_type(vk::ImageViewType::TYPE_2D)
                .format(format)
                .components(vk::ComponentMapping::default())
                .subresource_range(vk::ImageSubresourceRange {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    base_mip_level: 0,
                    level_count: 1,
                    base_array_layer: 0,
                    layer_count: 1,
                }),
            None,
        )
        .map_err(|e| format!("create_image_view: {e:?}"))?;
    Ok((image, view, memory))
}

unsafe fn transition_image(
    device: &Device,
    cmd: vk::CommandBuffer,
    image: vk::Image,
    old_layout: vk::ImageLayout,
    new_layout: vk::ImageLayout,
    src_stage: vk::PipelineStageFlags,
    dst_stage: vk::PipelineStageFlags,
    src_access: vk::AccessFlags,
    dst_access: vk::AccessFlags,
) {
    let barrier = vk::ImageMemoryBarrier::default()
        .old_layout(old_layout)
        .new_layout(new_layout)
        .src_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
        .dst_queue_family_index(vk::QUEUE_FAMILY_IGNORED)
        .image(image)
        .subresource_range(vk::ImageSubresourceRange {
            aspect_mask: vk::ImageAspectFlags::COLOR,
            base_mip_level: 0,
            level_count: 1,
            base_array_layer: 0,
            layer_count: 1,
        })
        .src_access_mask(src_access)
        .dst_access_mask(dst_access);
    device.cmd_pipeline_barrier(
        cmd,
        src_stage,
        dst_stage,
        vk::DependencyFlags::empty(),
        &[],
        &[],
        &[barrier],
    );
}

impl FrameGen {
    unsafe fn push_frame(&mut self, data: *const u8, data_len: usize) -> Result<(), String> {
        let w = self.tex_extent.width;
        let h = self.tex_extent.height;
        let expected = w as usize * h as usize * 4;
        if data_len < expected {
            return Err(format!(
                "frame buffer too small: {} < {}",
                data_len, expected
            ));
        }

        // Upload rewrites/samples both textures, so wait until any in-flight
        // present pass that samples them has finished before touching them.
        self.device
            .wait_for_fences(&[self.upload_fence, self.render_fence], true, u64::MAX)
            .map_err(|e| format!("wait upload/render fence: {e:?}"))?;
        self.device
            .reset_fences(&[self.upload_fence])
            .map_err(|e| format!("reset upload fence: {e:?}"))?;

        std::ptr::copy_nonoverlapping(data, self.staging_ptr, expected);

        self.device
            .reset_command_buffer(self.cmd_upload, vk::CommandBufferResetFlags::empty())
            .map_err(|e| format!("reset upload cmd: {e:?}"))?;
        self.device
            .begin_command_buffer(
                self.cmd_upload,
                &vk::CommandBufferBeginInfo::default()
                    .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT),
            )
            .map_err(|e| format!("begin upload cmd: {e:?}"))?;

        let cmd = self.cmd_upload;

        if self.has_prev {
            // prev <- old curr
            transition_image(
                &self.device,
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::SHADER_READ,
                vk::AccessFlags::TRANSFER_READ,
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_prev.image,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::SHADER_READ,
                vk::AccessFlags::TRANSFER_WRITE,
            );
            let copy = vk::ImageCopy::default()
                .src_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .dst_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .src_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
                .dst_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
                .extent(vk::Extent3D {
                    width: w,
                    height: h,
                    depth: 1,
                });
            self.device.cmd_copy_image(
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                self.tex_prev.image,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                &[copy],
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_prev.image,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::PipelineStageFlags::TRANSFER,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::AccessFlags::TRANSFER_WRITE,
                vk::AccessFlags::SHADER_READ,
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::PipelineStageFlags::TRANSFER,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::TRANSFER_READ,
                vk::AccessFlags::TRANSFER_WRITE,
            );
        } else {
            // First frame: the textures were created with UNDEFINED layout and
            // never written, so the barrier must start from UNDEFINED.
            transition_image(
                &self.device,
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::UNDEFINED,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::PipelineStageFlags::TOP_OF_PIPE,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::empty(),
                vk::AccessFlags::TRANSFER_WRITE,
            );
        }

        let region = vk::BufferImageCopy::default()
            .buffer_offset(0)
            .buffer_row_length(0)
            .buffer_image_height(0)
            .image_subresource(vk::ImageSubresourceLayers {
                aspect_mask: vk::ImageAspectFlags::COLOR,
                mip_level: 0,
                base_array_layer: 0,
                layer_count: 1,
            })
            .image_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
            .image_extent(vk::Extent3D {
                width: w,
                height: h,
                depth: 1,
            });
        self.device.cmd_copy_buffer_to_image(
            cmd,
            self.staging_buffer,
            self.tex_curr.image,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            &[region],
        );
        transition_image(
            &self.device,
            cmd,
            self.tex_curr.image,
            vk::ImageLayout::TRANSFER_DST_OPTIMAL,
            vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
            vk::PipelineStageFlags::TRANSFER,
            vk::PipelineStageFlags::FRAGMENT_SHADER,
            vk::AccessFlags::TRANSFER_WRITE,
            vk::AccessFlags::SHADER_READ,
        );

        // Keep the last uploaded frame in prev when this was the first frame.
        if !self.has_prev {
            let copy = vk::ImageCopy::default()
                .src_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .dst_subresource(vk::ImageSubresourceLayers {
                    aspect_mask: vk::ImageAspectFlags::COLOR,
                    mip_level: 0,
                    base_array_layer: 0,
                    layer_count: 1,
                })
                .src_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
                .dst_offset(vk::Offset3D { x: 0, y: 0, z: 0 })
                .extent(vk::Extent3D {
                    width: w,
                    height: h,
                    depth: 1,
                });
            // prev was never written (UNDEFINED); transition for the seed copy.
            transition_image(
                &self.device,
                cmd,
                self.tex_prev.image,
                vk::ImageLayout::UNDEFINED,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::PipelineStageFlags::TOP_OF_PIPE,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::empty(),
                vk::AccessFlags::TRANSFER_WRITE,
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::PipelineStageFlags::TRANSFER,
                vk::AccessFlags::SHADER_READ,
                vk::AccessFlags::TRANSFER_READ,
            );
            self.device.cmd_copy_image(
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                self.tex_prev.image,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                &[copy],
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_prev.image,
                vk::ImageLayout::TRANSFER_DST_OPTIMAL,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::PipelineStageFlags::TRANSFER,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::AccessFlags::TRANSFER_WRITE,
                vk::AccessFlags::SHADER_READ,
            );
            transition_image(
                &self.device,
                cmd,
                self.tex_curr.image,
                vk::ImageLayout::TRANSFER_SRC_OPTIMAL,
                vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
                vk::PipelineStageFlags::TRANSFER,
                vk::PipelineStageFlags::FRAGMENT_SHADER,
                vk::AccessFlags::TRANSFER_READ,
                vk::AccessFlags::SHADER_READ,
            );
            self.has_prev = true;
        }

        self.device
            .end_command_buffer(cmd)
            .map_err(|e| format!("end upload cmd: {e:?}"))?;

        let cmds = [cmd];
        let submit = vk::SubmitInfo::default().command_buffers(&cmds);
        self.device
            .queue_submit(self.queue, &[submit], self.upload_fence)
            .map_err(|e| format!("submit upload: {e:?}"))?;
        self.uploaded_frames += 1;
        Ok(())
    }

    unsafe fn render(&mut self, blend: f32, strength: f32) -> Result<(), String> {
        // Sample only after the preceding upload has finished writing the
        // textures, and after any previous present pass completed.
        self.device
            .wait_for_fences(&[self.render_fence, self.upload_fence], true, u64::MAX)
            .map_err(|e| format!("wait render/upload fence: {e:?}"))?;
        self.device
            .reset_fences(&[self.render_fence])
            .map_err(|e| format!("reset render fence: {e:?}"))?;

        let (idx, _suboptimal) = match self.swapchain_loader.acquire_next_image(
            self.swapchain,
            u64::MAX,
            self.image_available,
            vk::Fence::null(),
        ) {
            Ok(v) => v,
            Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => return Err("swapchain out of date".into()),
            Err(e) => return Err(format!("acquire_next_image: {e:?}")),
        };

        let cmd = self.cmd_render;
        self.device
            .reset_command_buffer(cmd, vk::CommandBufferResetFlags::empty())
            .map_err(|e| format!("reset render cmd: {e:?}"))?;
        self.device
            .begin_command_buffer(
                cmd,
                &vk::CommandBufferBeginInfo::default()
                    .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT),
            )
            .map_err(|e| format!("begin render cmd: {e:?}"))?;

        let clear = vk::ClearValue {
            color: vk::ClearColorValue {
                float32: [0.0, 0.0, 0.0, 1.0],
            },
        };
        let rp_begin = vk::RenderPassBeginInfo::default()
            .render_pass(self.render_pass)
            .framebuffer(self.framebuffers[idx as usize])
            .render_area(vk::Rect2D {
                offset: vk::Offset2D { x: 0, y: 0 },
                extent: self.extent,
            })
            .clear_values(std::slice::from_ref(&clear));
        self.device
            .cmd_begin_render_pass(cmd, &rp_begin, vk::SubpassContents::INLINE);
        self.device
            .cmd_bind_pipeline(cmd, vk::PipelineBindPoint::GRAPHICS, self.pipeline);
        // Dynamic viewport/scissor set AFTER pipeline binding (binding resets
        // dynamic state): the swapchain extent can change without a full
        // engine re-init (system window resize), so never rely on the
        // pipeline's static viewport here.
        self.device.cmd_set_viewport(
            cmd,
            0,
            &[vk::Viewport {
                x: 0.0,
                y: 0.0,
                width: self.extent.width as f32,
                height: self.extent.height as f32,
                min_depth: 0.0,
                max_depth: 1.0,
            }],
        );
        self.device.cmd_set_scissor(
            cmd,
            0,
            &[vk::Rect2D {
                offset: vk::Offset2D { x: 0, y: 0 },
                extent: self.extent,
            }],
        );
        let desc_sets = [self.descriptor_sets[idx as usize]];
        self.device.cmd_bind_descriptor_sets(
            cmd,
            vk::PipelineBindPoint::GRAPHICS,
            self.pipeline_layout,
            0,
            &desc_sets,
            &[],
        );

        let texel_x = 1.0f32 / self.tex_extent.width as f32;
        let texel_y = 1.0f32 / self.tex_extent.height as f32;
        let mut pc = [0u8; 16];
        pc[0..4].copy_from_slice(&texel_x.to_ne_bytes());
        pc[4..8].copy_from_slice(&texel_y.to_ne_bytes());
        pc[8..12].copy_from_slice(&blend.to_ne_bytes());
        pc[12..16].copy_from_slice(&strength.to_ne_bytes());
        self.device.cmd_push_constants(
            cmd,
            self.pipeline_layout,
            vk::ShaderStageFlags::FRAGMENT,
            0,
            &pc,
        );
        self.device.cmd_draw(cmd, 3, 1, 0, 0);
        self.device.cmd_end_render_pass(cmd);
        self.device
            .end_command_buffer(cmd)
            .map_err(|e| format!("end render cmd: {e:?}"))?;

        let wait_sems = [self.image_available];
        let wait_stages = [vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT];
        let signal_sems = [self.render_finished[idx as usize]];
        let cmds = [cmd];
        let submit = vk::SubmitInfo::default()
            .wait_semaphores(&wait_sems)
            .wait_dst_stage_mask(&wait_stages)
            .command_buffers(&cmds)
            .signal_semaphores(&signal_sems);
        self.device
            .queue_submit(self.queue, &[submit], self.render_fence)
            .map_err(|e| format!("submit render: {e:?}"))?;

        let swapchains = [self.swapchain];
        let indices = [idx];
        let present = vk::PresentInfoKHR::default()
            .wait_semaphores(&signal_sems)
            .swapchains(&swapchains)
            .image_indices(&indices);
        match self.swapchain_loader.queue_present(self.queue, &present) {
            Ok(_) => {}
            Err(vk::Result::ERROR_OUT_OF_DATE_KHR) => return Err("swapchain out of date".into()),
            Err(e) => return Err(format!("queue_present: {e:?}")),
        }
        self.generated_frames += 1;
        Ok(())
    }

    unsafe fn destroy(mut self) {
        let _ = self.device.device_wait_idle();
        for s in self.render_finished.drain(..) {
            self.device.destroy_semaphore(s, None);
        }
        self.device.destroy_semaphore(self.image_available, None);
        self.device.destroy_fence(self.render_fence, None);
        self.device.destroy_fence(self.upload_fence, None);
        self.device.destroy_command_pool(self.command_pool, None);
        self.device.destroy_sampler(self.sampler, None);
        self.device.destroy_pipeline(self.pipeline, None);
        self.device
            .destroy_pipeline_layout(self.pipeline_layout, None);
        self.device
            .destroy_descriptor_pool(self.descriptor_pool, None);
        self.device
            .destroy_descriptor_set_layout(self.descriptor_layout, None);
        for fb in self.framebuffers.drain(..) {
            self.device.destroy_framebuffer(fb, None);
        }
        self.device.destroy_render_pass(self.render_pass, None);
        for v in self.swapchain_views.drain(..) {
            self.device.destroy_image_view(v, None);
        }
        self.swapchain_loader
            .destroy_swapchain(self.swapchain, None);
        self.device.destroy_buffer(self.staging_buffer, None);
        self.device.free_memory(self.staging_memory, None);
        self.device.destroy_buffer(self.stamp_buffer, None);
        self.device.free_memory(self.stamp_memory, None);
        for t in [&self.tex_prev, &self.tex_curr] {
            self.device.destroy_image_view(t.view, None);
            self.device.destroy_image(t.image, None);
            self.device.free_memory(t.memory, None);
        }
        self.device.destroy_device(None);
        self.surface_loader.destroy_surface(self.surface, None);
        anative_window_release(self._anw);
        // instance + entry drop afterwards
    }
}

unsafe fn create_frame_gen(
    anw: *mut c_void,
    out_w: u32,
    out_h: u32,
    tex_w: u32,
    tex_h: u32,
) -> Result<FrameGen, String> {
    let entry = Entry::load().map_err(|e| format!("Vulkan loader failed: {e}"))?;

    let app_name = b"GameBooster\0";
    let app_info = vk::ApplicationInfo::default()
        .application_name(std::ffi::CStr::from_bytes_with_nul_unchecked(app_name))
        .application_version(vk::make_api_version(0, 1, 0, 0))
        .api_version(vk::make_api_version(0, 1, 1, 0));

    let ext_names = [
        vk::KHR_SURFACE_NAME.as_ptr(),
        vk::KHR_ANDROID_SURFACE_NAME.as_ptr(),
    ];
    let instance_info = vk::InstanceCreateInfo::default()
        .application_info(&app_info)
        .enabled_extension_names(&ext_names);
    let instance = entry
        .create_instance(&instance_info, None)
        .map_err(|e| format!("create_instance: {e:?}"))?;

    let android_surface_loader =
        ash::khr::android_surface::Instance::new(&entry, &instance);
    let surface = android_surface_loader
        .create_android_surface(
            &vk::AndroidSurfaceCreateInfoKHR::default().window(anw as *mut vk::ANativeWindow),
            None,
        )
        .map_err(|e| format!("create_android_surface: {e:?}"))?;

    let surface_loader = ash::khr::surface::Instance::new(&entry, &instance);

    let physical_devices = instance
        .enumerate_physical_devices()
        .map_err(|e| format!("enumerate_physical_devices: {e:?}"))?;
    if physical_devices.is_empty() {
        return Err("no Vulkan physical devices".into());
    }

    let mut chosen: Option<(vk::PhysicalDevice, u32)> = None;
    'outer: for pd in physical_devices {
        let families = instance.get_physical_device_queue_family_properties(pd);
        for (i, fam) in families.iter().enumerate() {
            let graphics = fam.queue_flags.contains(vk::QueueFlags::GRAPHICS);
            if !graphics {
                continue;
            }
            let present = surface_loader
                .get_physical_device_surface_support(pd, i as u32, surface)
                .unwrap_or(false);
            if present {
                chosen = Some((pd, i as u32));
                break 'outer;
            }
        }
    }
    let (physical_device, queue_family_index) =
        chosen.ok_or_else(|| "no graphics+present queue family".to_string())?;

    let priorities = [1.0f32];
    let queue_info = [vk::DeviceQueueCreateInfo::default()
        .queue_family_index(queue_family_index)
        .queue_priorities(&priorities)];
    let device_ext_names = [vk::KHR_SWAPCHAIN_NAME.as_ptr()];
    let device_info = vk::DeviceCreateInfo::default()
        .queue_create_infos(&queue_info)
        .enabled_extension_names(&device_ext_names);
    let device = instance
        .create_device(physical_device, &device_info, None)
        .map_err(|e| format!("create_device: {e:?}"))?;
    let queue = device.get_device_queue(queue_family_index, 0);
    let swapchain_loader = ash::khr::swapchain::Device::new(&instance, &device);

    let caps = surface_loader
        .get_physical_device_surface_capabilities(physical_device, surface)
        .map_err(|e| format!("surface capabilities: {e:?}"))?;
    let formats = surface_loader
        .get_physical_device_surface_formats(physical_device, surface)
        .map_err(|e| format!("surface formats: {e:?}"))?;
    if formats.is_empty() {
        return Err("no surface formats".into());
    }
    let preferred = [
        vk::Format::R8G8B8A8_UNORM,
        vk::Format::B8G8R8A8_UNORM,
        vk::Format::R8G8B8A8_SRGB,
        vk::Format::B8G8R8A8_SRGB,
    ];
    let mut chosen_format = formats[0];
    for want in preferred {
        if let Some(f) = formats.iter().find(|f| f.format == want) {
            chosen_format = *f;
            break;
        }
    }
    let extent = vk::Extent2D {
        width: if caps.current_extent.width != u32::MAX {
            caps.current_extent.width
        } else {
            out_w
        },
        height: if caps.current_extent.height != u32::MAX {
            caps.current_extent.height
        } else {
            out_h
        },
    };

    let present_modes = surface_loader
        .get_physical_device_surface_present_modes(physical_device, surface)
        .unwrap_or_default();
    // FIFO paces presentation to the display vsync so interpolated frames are
    // shown instead of being discarded by immediate/mailbox modes.
    let present_mode = if present_modes.contains(&vk::PresentModeKHR::FIFO) {
        vk::PresentModeKHR::FIFO
    } else {
        vk::PresentModeKHR::MAILBOX
    };

    let mut image_count = (caps.min_image_count + 1).max(3);
    if caps.max_image_count > 0 && image_count > caps.max_image_count {
        image_count = caps.max_image_count;
    }

    let mut composite_alpha = vk::CompositeAlphaFlagsKHR::OPAQUE;
    if !caps
        .supported_composite_alpha
        .contains(vk::CompositeAlphaFlagsKHR::OPAQUE)
    {
        if caps
            .supported_composite_alpha
            .contains(vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED)
        {
            composite_alpha = vk::CompositeAlphaFlagsKHR::PRE_MULTIPLIED;
        } else if caps
            .supported_composite_alpha
            .contains(vk::CompositeAlphaFlagsKHR::POST_MULTIPLIED)
        {
            composite_alpha = vk::CompositeAlphaFlagsKHR::POST_MULTIPLIED;
        } else {
            composite_alpha = vk::CompositeAlphaFlagsKHR::INHERIT;
        }
    }

    // Prefer IDENTITY: the SurfaceView is already sized to the current display
    // orientation, so unrotated fullscreen rendering is correct. Using
    // current_transform without pre-rotating the shader output can present
    // rotated/vertical frames on rotated surfaces.
    let pre_transform =
        if caps.supported_transforms.contains(vk::SurfaceTransformFlagsKHR::IDENTITY) {
            vk::SurfaceTransformFlagsKHR::IDENTITY
        } else {
            caps.current_transform
        };

    let swapchain_info = vk::SwapchainCreateInfoKHR::default()
        .surface(surface)
        .min_image_count(image_count)
        .image_format(chosen_format.format)
        .image_color_space(chosen_format.color_space)
        .image_extent(extent)
        .image_array_layers(1)
        .image_usage(vk::ImageUsageFlags::COLOR_ATTACHMENT | vk::ImageUsageFlags::TRANSFER_DST)
        .image_sharing_mode(vk::SharingMode::EXCLUSIVE)
        .pre_transform(pre_transform)
        .composite_alpha(composite_alpha)
        .present_mode(present_mode)
        .clipped(true);
    let swapchain = swapchain_loader
        .create_swapchain(&swapchain_info, None)
        .map_err(|e| format!("create_swapchain: {e:?}"))?;
    let swapchain_images = swapchain_loader
        .get_swapchain_images(swapchain)
        .map_err(|e| format!("get_swapchain_images: {e:?}"))?;

    let render_pass = device
        .create_render_pass(
            &vk::RenderPassCreateInfo::default()
                .attachments(&[vk::AttachmentDescription::default()
                    .format(chosen_format.format)
                    .samples(vk::SampleCountFlags::TYPE_1)
                    .load_op(vk::AttachmentLoadOp::CLEAR)
                    .store_op(vk::AttachmentStoreOp::STORE)
                    .stencil_load_op(vk::AttachmentLoadOp::DONT_CARE)
                    .stencil_store_op(vk::AttachmentStoreOp::DONT_CARE)
                    .initial_layout(vk::ImageLayout::UNDEFINED)
                    .final_layout(vk::ImageLayout::PRESENT_SRC_KHR)])
                .subpasses(&[vk::SubpassDescription::default()
                    .pipeline_bind_point(vk::PipelineBindPoint::GRAPHICS)
                    .color_attachments(&[vk::AttachmentReference {
                        attachment: 0,
                        layout: vk::ImageLayout::COLOR_ATTACHMENT_OPTIMAL,
                    }])])
                .dependencies(&[vk::SubpassDependency {
                    src_subpass: vk::SUBPASS_EXTERNAL,
                    dst_subpass: 0,
                    src_stage_mask: vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT,
                    dst_stage_mask: vk::PipelineStageFlags::COLOR_ATTACHMENT_OUTPUT,
                    src_access_mask: vk::AccessFlags::empty(),
                    dst_access_mask: vk::AccessFlags::COLOR_ATTACHMENT_WRITE,
                    dependency_flags: vk::DependencyFlags::empty(),
                }]),
            None,
        )
        .map_err(|e| format!("create_render_pass: {e:?}"))?;

    let mut swapchain_views = Vec::with_capacity(swapchain_images.len());
    let mut framebuffers = Vec::with_capacity(swapchain_images.len());
    for &img in &swapchain_images {
        let view = device
            .create_image_view(
                &vk::ImageViewCreateInfo::default()
                    .image(img)
                    .view_type(vk::ImageViewType::TYPE_2D)
                    .format(chosen_format.format)
                    .components(vk::ComponentMapping::default())
                    .subresource_range(vk::ImageSubresourceRange {
                        aspect_mask: vk::ImageAspectFlags::COLOR,
                        base_mip_level: 0,
                        level_count: 1,
                        base_array_layer: 0,
                        layer_count: 1,
                    }),
                None,
            )
            .map_err(|e| format!("swapchain image view: {e:?}"))?;
        let fb = device
            .create_framebuffer(
                &vk::FramebufferCreateInfo::default()
                    .render_pass(render_pass)
                    .attachments(&[view])
                    .width(extent.width)
                    .height(extent.height)
                    .layers(1),
                None,
            )
            .map_err(|e| format!("framebuffer: {e:?}"))?;
        swapchain_views.push(view);
        framebuffers.push(fb);
    }
    let swapchain_image_count = swapchain_views.len();

    let descriptor_layout = device
        .create_descriptor_set_layout(
            &vk::DescriptorSetLayoutCreateInfo::default().bindings(&[
                vk::DescriptorSetLayoutBinding::default()
                    .binding(0)
                    .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                    .descriptor_count(1)
                    .stage_flags(vk::ShaderStageFlags::FRAGMENT),
                vk::DescriptorSetLayoutBinding::default()
                    .binding(1)
                    .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                    .descriptor_count(1)
                    .stage_flags(vk::ShaderStageFlags::FRAGMENT),
            ]),
            None,
        )
        .map_err(|e| format!("descriptor_set_layout: {e:?}"))?;

    let sampler = device
        .create_sampler(
            &vk::SamplerCreateInfo::default()
                .mag_filter(vk::Filter::LINEAR)
                .min_filter(vk::Filter::LINEAR)
                .mipmap_mode(vk::SamplerMipmapMode::LINEAR)
                .address_mode_u(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                .address_mode_v(vk::SamplerAddressMode::CLAMP_TO_EDGE)
                .address_mode_w(vk::SamplerAddressMode::CLAMP_TO_EDGE),
            None,
        )
        .map_err(|e| format!("sampler: {e:?}"))?;

    let pipeline_layout = device
        .create_pipeline_layout(
            &vk::PipelineLayoutCreateInfo::default()
                .set_layouts(&[descriptor_layout])
                .push_constant_ranges(&[vk::PushConstantRange {
                    stage_flags: vk::ShaderStageFlags::FRAGMENT,
                    offset: 0,
                    size: 16,
                }]),
            None,
        )
        .map_err(|e| format!("pipeline_layout: {e:?}"))?;

    let vert_bytes = spv_words(VERT_SPV)?;
    let frag_bytes = spv_words(FRAG_SPV)?;
    let vert_module = device
        .create_shader_module(
            &vk::ShaderModuleCreateInfo::default().code(vert_bytes),
            None,
        )
        .map_err(|e| format!("vert shader: {e:?}"))?;
    let frag_module = device
        .create_shader_module(
            &vk::ShaderModuleCreateInfo::default().code(frag_bytes),
            None,
        )
        .map_err(|e| format!("frag shader: {e:?}"))?;

    let stages = [
        vk::PipelineShaderStageCreateInfo::default()
            .stage(vk::ShaderStageFlags::VERTEX)
            .module(vert_module)
            .name(std::ffi::CStr::from_bytes_with_nul_unchecked(b"main\0")),
        vk::PipelineShaderStageCreateInfo::default()
            .stage(vk::ShaderStageFlags::FRAGMENT)
            .module(frag_module)
            .name(std::ffi::CStr::from_bytes_with_nul_unchecked(b"main\0")),
    ];
    let vertex_input = vk::PipelineVertexInputStateCreateInfo::default();
    let input_assembly = vk::PipelineInputAssemblyStateCreateInfo::default()
        .topology(vk::PrimitiveTopology::TRIANGLE_LIST);
    let viewport = vk::Viewport {
        x: 0.0,
        y: 0.0,
        width: extent.width as f32,
        height: extent.height as f32,
        min_depth: 0.0,
        max_depth: 1.0,
    };
    let scissor = vk::Rect2D {
        offset: vk::Offset2D { x: 0, y: 0 },
        extent,
    };
    let viewport_state = vk::PipelineViewportStateCreateInfo::default()
        .viewports(std::slice::from_ref(&viewport))
        .scissors(std::slice::from_ref(&scissor));
    let rasterizer = vk::PipelineRasterizationStateCreateInfo::default()
        .polygon_mode(vk::PolygonMode::FILL)
        .cull_mode(vk::CullModeFlags::NONE)
        .front_face(vk::FrontFace::COUNTER_CLOCKWISE)
        .line_width(1.0);
    let multisampling = vk::PipelineMultisampleStateCreateInfo::default()
        .rasterization_samples(vk::SampleCountFlags::TYPE_1);
    let color_blend_attachment = vk::PipelineColorBlendAttachmentState::default()
        .color_write_mask(vk::ColorComponentFlags::RGBA)
        .blend_enable(false);
    let color_blend = vk::PipelineColorBlendStateCreateInfo::default()
        .attachments(std::slice::from_ref(&color_blend_attachment));
    let dynamic_state = vk::PipelineDynamicStateCreateInfo::default()
        .dynamic_states(&[vk::DynamicState::VIEWPORT, vk::DynamicState::SCISSOR]);

    let pipeline_info = vk::GraphicsPipelineCreateInfo::default()
        .stages(&stages)
        .vertex_input_state(&vertex_input)
        .input_assembly_state(&input_assembly)
        .viewport_state(&viewport_state)
        .dynamic_state(&dynamic_state)
        .rasterization_state(&rasterizer)
        .multisample_state(&multisampling)
        .color_blend_state(&color_blend)
        .layout(pipeline_layout)
        .render_pass(render_pass)
        .subpass(0);
    let pipeline = device
        .create_graphics_pipelines(vk::PipelineCache::null(), &[pipeline_info], None)
        .map_err(|(_, e)| format!("create_graphics_pipelines: {e:?}"))?
        .into_iter()
        .next()
        .ok_or_else(|| "no pipeline created".to_string())?;
    device.destroy_shader_module(vert_module, None);
    device.destroy_shader_module(frag_module, None);

    let mem_props = instance.get_physical_device_memory_properties(physical_device);

    let tex_extent = vk::Extent2D {
        width: tex_w.max(2),
        height: tex_h.max(2),
    };
    let (curr_img, curr_view, curr_mem) = create_image_and_view(
        &device,
        &mem_props,
        vk::Format::R8G8B8A8_UNORM,
        tex_extent,
        vk::ImageUsageFlags::TRANSFER_DST
            | vk::ImageUsageFlags::TRANSFER_SRC
            | vk::ImageUsageFlags::SAMPLED,
    )?;
    let (prev_img, prev_view, prev_mem) = create_image_and_view(
        &device,
        &mem_props,
        vk::Format::R8G8B8A8_UNORM,
        tex_extent,
        vk::ImageUsageFlags::TRANSFER_DST
            | vk::ImageUsageFlags::TRANSFER_SRC
            | vk::ImageUsageFlags::SAMPLED,
    )?;

    let staging_size = tex_extent.width as vk::DeviceSize
        * tex_extent.height as vk::DeviceSize
        * 4;
    let staging_buffer = device
        .create_buffer(
            &vk::BufferCreateInfo::default()
                .size(staging_size)
                .usage(vk::BufferUsageFlags::TRANSFER_SRC)
                .sharing_mode(vk::SharingMode::EXCLUSIVE),
            None,
        )
        .map_err(|e| format!("staging buffer: {e:?}"))?;
    let staging_req = device.get_buffer_memory_requirements(staging_buffer);
    let staging_type = find_memory_type(
        &mem_props,
        staging_req.memory_type_bits,
        vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT,
        vk::MemoryPropertyFlags::empty(),
    )
    .ok_or_else(|| "no host-visible coherent memory".to_string())?;
    let staging_memory = device
        .allocate_memory(
            &vk::MemoryAllocateInfo::default()
                .allocation_size(staging_req.size)
                .memory_type_index(staging_type),
            None,
        )
        .map_err(|e| format!("allocate staging memory: {e:?}"))?;
    device
        .bind_buffer_memory(staging_buffer, staging_memory, 0)
        .map_err(|e| format!("bind staging memory: {e:?}"))?;
    let staging_ptr = device
        .map_memory(staging_memory, 0, staging_size, vk::MemoryMapFlags::empty())
        .map_err(|e| format!("map staging memory: {e:?}"))? as *mut u8;

    // Tiny timestamp buffer (kept for future frame timing metrics).
    let stamp_buffer = device
        .create_buffer(
            &vk::BufferCreateInfo::default()
                .size(16)
                .usage(vk::BufferUsageFlags::UNIFORM_BUFFER)
                .sharing_mode(vk::SharingMode::EXCLUSIVE),
            None,
        )
        .map_err(|e| format!("stamp buffer: {e:?}"))?;
    let stamp_req = device.get_buffer_memory_requirements(stamp_buffer);
    let stamp_type = find_memory_type(
        &mem_props,
        stamp_req.memory_type_bits,
        vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT,
        vk::MemoryPropertyFlags::empty(),
    )
    .ok_or_else(|| "no host memory for stamp".to_string())?;
    let stamp_memory = device
        .allocate_memory(
            &vk::MemoryAllocateInfo::default()
                .allocation_size(stamp_req.size)
                .memory_type_index(stamp_type),
            None,
        )
        .map_err(|e| format!("stamp memory: {e:?}"))?;
    device
        .bind_buffer_memory(stamp_buffer, stamp_memory, 0)
        .map_err(|e| format!("bind stamp: {e:?}"))?;

    let descriptor_pool = device
        .create_descriptor_pool(
            &vk::DescriptorPoolCreateInfo::default()
                .max_sets(swapchain_image_count as u32)
                .pool_sizes(&[vk::DescriptorPoolSize {
                    ty: vk::DescriptorType::COMBINED_IMAGE_SAMPLER,
                    descriptor_count: (swapchain_image_count * 2) as u32,
                }]),
            None,
        )
        .map_err(|e| format!("descriptor_pool: {e:?}"))?;
    let layouts = vec![descriptor_layout; swapchain_image_count];
    let descriptor_sets = device
        .allocate_descriptor_sets(
            &vk::DescriptorSetAllocateInfo::default()
                .descriptor_pool(descriptor_pool)
                .set_layouts(&layouts),
        )
        .map_err(|e| format!("allocate_descriptor_sets: {e:?}"))?;

    let prev_info = vk::DescriptorImageInfo::default()
        .sampler(sampler)
        .image_view(prev_view)
        .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL);
    let curr_info = vk::DescriptorImageInfo::default()
        .sampler(sampler)
        .image_view(curr_view)
        .image_layout(vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL);
    for &set in &descriptor_sets {
        let writes = [
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(0)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .image_info(std::slice::from_ref(&prev_info)),
            vk::WriteDescriptorSet::default()
                .dst_set(set)
                .dst_binding(1)
                .descriptor_type(vk::DescriptorType::COMBINED_IMAGE_SAMPLER)
                .image_info(std::slice::from_ref(&curr_info)),
        ];
        device.update_descriptor_sets(&writes, &[]);
    }

    let command_pool = device
        .create_command_pool(
            &vk::CommandPoolCreateInfo::default()
                .queue_family_index(queue_family_index)
                .flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER),
            None,
        )
        .map_err(|e| format!("command_pool: {e:?}"))?;
    let cmd_bufs = device
        .allocate_command_buffers(
            &vk::CommandBufferAllocateInfo::default()
                .command_pool(command_pool)
                .level(vk::CommandBufferLevel::PRIMARY)
                .command_buffer_count(2),
        )
        .map_err(|e| format!("allocate_command_buffers: {e:?}"))?;
    let cmd_upload = cmd_bufs[0];
    let cmd_render = cmd_bufs[1];

    // Transition both textures to SHADER_READ_ONLY on first use.
    device
        .begin_command_buffer(
            cmd_upload,
            &vk::CommandBufferBeginInfo::default()
                .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT),
        )
        .map_err(|e| format!("init cmd begin: {e:?}"))?;
    for img in [curr_img, prev_img] {
        transition_image(
            &device,
            cmd_upload,
            img,
            vk::ImageLayout::UNDEFINED,
            vk::ImageLayout::SHADER_READ_ONLY_OPTIMAL,
            vk::PipelineStageFlags::TOP_OF_PIPE,
            vk::PipelineStageFlags::FRAGMENT_SHADER,
            vk::AccessFlags::empty(),
            vk::AccessFlags::SHADER_READ,
        );
    }
    device
        .end_command_buffer(cmd_upload)
        .map_err(|e| format!("init cmd end: {e:?}"))?;
    let upload_fence = device
        .create_fence(
            &vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED),
            None,
        )
        .map_err(|e| format!("upload fence: {e:?}"))?;
    let init_cmds = [cmd_upload];
    let submit = vk::SubmitInfo::default().command_buffers(&init_cmds);
    device
        .queue_submit(queue, &[submit], upload_fence)
        .map_err(|e| format!("init submit: {e:?}"))?;

    let render_fence = device
        .create_fence(
            &vk::FenceCreateInfo::default().flags(vk::FenceCreateFlags::SIGNALED),
            None,
        )
        .map_err(|e| format!("render fence: {e:?}"))?;
    let image_available = device
        .create_semaphore(&vk::SemaphoreCreateInfo::default(), None)
        .map_err(|e| format!("image_available semaphore: {e:?}"))?;
    let mut render_finished = Vec::with_capacity(swapchain_image_count);
    for _ in 0..swapchain_image_count {
        render_finished.push(
            device
                .create_semaphore(&vk::SemaphoreCreateInfo::default(), None)
                .map_err(|e| format!("render_finished semaphore: {e:?}"))?,
        );
    }

    Ok(FrameGen {
        device,
        surface_loader,
        surface,
        swapchain_loader,
        queue,
        swapchain,
        swapchain_views,
        extent,
        render_pass,
        framebuffers,
        pipeline_layout,
        pipeline,
        sampler,
        descriptor_layout,
        descriptor_pool,
        descriptor_sets,
        tex_extent,
        tex_prev: Tex {
            image: prev_img,
            view: prev_view,
            memory: prev_mem,
        },
        tex_curr: Tex {
            image: curr_img,
            view: curr_view,
            memory: curr_mem,
        },
        staging_buffer,
        staging_memory,
        staging_ptr,
        stamp_buffer,
        stamp_memory,
        command_pool,
        cmd_upload,
        cmd_render,
        upload_fence,
        render_fence,
        image_available,
        render_finished,
        has_prev: false,
        generated_frames: 0,
        uploaded_frames: 0,
        _entry: entry,
        _instance: instance,
        _physical_device: physical_device,
        _anw: anw,
    })
}

static STATE: Mutex<Option<FrameGen>> = Mutex::new(None);
static LAST_ERROR: Mutex<String> = Mutex::new(String::new());

fn set_error(msg: impl Into<String>) {
    if let Ok(mut e) = LAST_ERROR.lock() {
        *e = msg.into();
    }
}

fn take_error() -> String {
    LAST_ERROR
        .lock()
        .map(|mut e| std::mem::take(&mut *e))
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeInit<'local>(
    env: JNIEnv<'local>,
    _class: JObject<'local>,
    surface: JObject<'local>,
    width: jint,
    height: jint,
    tex_width: jint,
    tex_height: jint,
) -> jint {
    let raw_env = env.get_raw();
    let raw_surface = surface.as_raw();
    // Ensure no pending exception blocks JNI calls after engine setup.
    let _ = env.exception_clear();
    let anw = unsafe { anative_window_from_surface(raw_env, raw_surface) };
    if anw.is_null() {
        set_error("ANativeWindow_fromSurface returned null");
        return -1;
    }
    let result = unsafe {
        create_frame_gen(
            anw,
            width.max(1) as u32,
            height.max(1) as u32,
            tex_width.max(2) as u32,
            tex_height.max(2) as u32,
        )
    };
    match result {
        Ok(fg) => {
            if let Ok(mut guard) = STATE.lock() {
                if let Some(old) = guard.take() {
                    unsafe { old.destroy() };
                }
                *guard = Some(fg);
            }
            0
        }
        Err(e) => {
            set_error(e);
            -2
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativePushFrame<'local>(
    env: JNIEnv<'local>,
    _class: JObject<'local>,
    buffer: JObject<'local>,
) -> jint {
    let buf_ref: &JByteBuffer = (&buffer).into();
    let addr = match env.get_direct_buffer_address(buf_ref) {
        Ok(p) => p as *const u8,
        Err(_) => {
            set_error("frame buffer is not a direct ByteBuffer");
            return -1;
        }
    };
    let cap = env.get_direct_buffer_capacity(buf_ref).unwrap_or(0);
    let mut guard = match STATE.lock() {
        Ok(g) => g,
        Err(_) => return -2,
    };
    let fg = match guard.as_mut() {
        Some(f) => f,
        None => {
            set_error("engine not initialized");
            return -3;
        }
    };
    match unsafe { fg.push_frame(addr, cap) } {
        Ok(()) => 0,
        Err(e) => {
            set_error(e);
            -4
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeRender(
    _env: JNIEnv,
    _class: JObject,
    blend: jfloat,
    strength: jfloat,
) -> jint {
    let mut guard = match STATE.lock() {
        Ok(g) => g,
        Err(_) => return -2,
    };
    let fg = match guard.as_mut() {
        Some(f) => f,
        None => return -3,
    };
    match unsafe { fg.render(blend, strength) } {
        Ok(()) => 0,
        Err(e) => {
            // -5 tells the Kotlin layer the swapchain went out of date (the
            // surface was resized outside our rotation path); it should
            // re-init the engine instead of retrying a dead swapchain.
            let code = if e == "swapchain out of date" { -5 } else { -4 };
            set_error(e);
            code
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeDestroy(
    _env: JNIEnv,
    _class: JObject,
) -> jint {
    if let Ok(mut guard) = STATE.lock() {
        if let Some(fg) = guard.take() {
            unsafe { fg.destroy() };
        }
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeStats<'local>(
    env: JNIEnv<'local>,
    _class: JObject<'local>,
) -> jlongArray {
    let (gen, up, tw, th) = {
        match STATE.lock() {
            Ok(g) => match g.as_ref() {
                Some(f) => (
                    f.generated_frames as jlong,
                    f.uploaded_frames as jlong,
                    f.tex_extent.width as jlong,
                    f.tex_extent.height as jlong,
                ),
                None => (0, 0, 0, 0),
            },
            Err(_) => (0, 0, 0, 0),
        }
    };
    let arr = match env.new_long_array(4) {
        Ok(a) => a,
        Err(_) => return std::ptr::null_mut(),
    };
    let _ = env.set_long_array_region(&arr, 0, &[gen, up, tw, th]);
    arr.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeLastError<'local>(
    env: JNIEnv<'local>,
    _class: JObject<'local>,
) -> jstring {
    let msg = take_error();
    env.new_string(msg)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_gamebooster_app_framegen_NativeFrameGen_nativeVersion<'local>(
    env: JNIEnv<'local>,
    _class: JObject<'local>,
) -> jstring {
    env.new_string("framegen-vulkan-0.1.0")
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}
