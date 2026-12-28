//! 外部原生插件加载器（对齐 `app/src/main/native/include/splyra_plugin.h` ABI v1）
//!
//! 职责：
//! 1. 向 `SplyraHostApi` 填入 LuaJIT C API 与 Splyra 公共原语指针，让独立插件仓（如 `splyra-emu`、`splyra-ebpf`、`splyra-trace`）
//!    在不携带第二份 LuaJIT 的前提下安全注册 Lua 模块。
//! 2. 按需在 `package.preload[modName]` 挂载懒加载器，首次 `require(modName)` 时通过 `dlopen` + `dlsym("splyra_plugin_init")` 加载；
//!    缺失插件或初始化失败时返回优雅降级桩表（`isAvailable() == false`），绝不崩溃。
//! 3. 对接 `Splyra.reset()` 逆序执行插件注册的 `register_reset_cb`，并提供插件枚举 / `.so` 探针 JSON 给宿主 UI。
const std = @import("std");
const builtin = @import("builtin");
const lua = @import("../head/luajit.zig");
const bionic = @import("../head/bionic.zig");
const jni = @import("../head/jni.zig");
const log = @import("../libs/log.zig");
const sync = @import("../core/sync.zig");
const lua_engine = @import("lua_engine.zig");
const helpers = @import("../lua_api/helpers.zig");

const TAG: [*:0]const u8 = "SplyraPlugin";
const is_android = builtin.abi == .android or builtin.abi == .androideabi;
const alloc = std.heap.page_allocator;

pub const ABI_VERSION: u32 = 1;
pub const RUNTIME_INJECT: u32 = 0;
pub const RUNTIME_SANDBOX: u32 = 1;
const SPLYRA_VERSION_Z: [*:0]const u8 = "0.5.0-abi1";

pub const ResetCbFn = *const fn (?*anyopaque) callconv(.c) void;

pub const SplyraHostApi = extern struct {
    abi_version: u32,
    struct_size: u32,
    splyra_version: [*:0]const u8,
    runtime_mode: u32,

    // 1. Lua 5.1 / LuaJIT stack & value operations
    lua_gettop: *const fn (?*lua.lua_State) callconv(.c) c_int,
    lua_settop: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_pushvalue: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_remove: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_type: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    lua_typename: *const fn (?*lua.lua_State, c_int) callconv(.c) [*c]const u8,

    lua_pushnil: *const fn (?*lua.lua_State) callconv(.c) void,
    lua_pushboolean: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_pushinteger: *const fn (?*lua.lua_State, lua.lua_Integer) callconv(.c) void,
    lua_pushnumber: *const fn (?*lua.lua_State, lua.lua_Number) callconv(.c) void,
    lua_pushlstring: *const fn (?*lua.lua_State, [*c]const u8, usize) callconv(.c) void,
    lua_pushstring: *const fn (?*lua.lua_State, [*c]const u8) callconv(.c) void,
    lua_pushlightuserdata: *const fn (?*lua.lua_State, ?*anyopaque) callconv(.c) void,
    lua_pushcclosure: *const fn (?*lua.lua_State, lua.lua_CFunction, c_int) callconv(.c) void,

    lua_toboolean: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    lua_tointeger: *const fn (?*lua.lua_State, c_int) callconv(.c) lua.lua_Integer,
    lua_tonumber: *const fn (?*lua.lua_State, c_int) callconv(.c) lua.lua_Number,
    lua_tolstring: *const fn (?*lua.lua_State, c_int, [*c]usize) callconv(.c) [*c]const u8,
    lua_touserdata: *const fn (?*lua.lua_State, c_int) callconv(.c) ?*anyopaque,

    lua_createtable: *const fn (?*lua.lua_State, c_int, c_int) callconv(.c) void,
    lua_gettable: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_settable: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_getfield: *const fn (?*lua.lua_State, c_int, [*c]const u8) callconv(.c) void,
    lua_setfield: *const fn (?*lua.lua_State, c_int, [*c]const u8) callconv(.c) void,
    lua_rawget: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_rawset: *const fn (?*lua.lua_State, c_int) callconv(.c) void,
    lua_rawgeti: *const fn (?*lua.lua_State, c_int, c_int) callconv(.c) void,
    lua_rawseti: *const fn (?*lua.lua_State, c_int, c_int) callconv(.c) void,
    lua_next: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    lua_objlen: *const fn (?*lua.lua_State, c_int) callconv(.c) usize,

    lua_newuserdata: *const fn (?*lua.lua_State, usize) callconv(.c) ?*anyopaque,
    luaL_newmetatable: *const fn (?*lua.lua_State, [*c]const u8) callconv(.c) c_int,
    luaL_getmetatable: *const fn (?*lua.lua_State, [*c]const u8) callconv(.c) void,
    lua_setmetatable: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    lua_getmetatable: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    luaL_checkudata: *const fn (?*lua.lua_State, c_int, [*c]const u8) callconv(.c) ?*anyopaque,
    luaL_testudata: *const fn (?*lua.lua_State, c_int, [*c]const u8) callconv(.c) ?*anyopaque,

    luaL_ref: *const fn (?*lua.lua_State, c_int) callconv(.c) c_int,
    luaL_unref: *const fn (?*lua.lua_State, c_int, c_int) callconv(.c) void,
    lua_pcall: *const fn (?*lua.lua_State, c_int, c_int, c_int) callconv(.c) c_int,
    lua_error: *const fn (?*lua.lua_State) callconv(.c) c_int,
    luaL_error: *const fn (?*lua.lua_State, [*c]const u8, ...) callconv(.c) c_int,

    // 2. Splyra host primitives
    log_msg: *const fn (c_int, ?[*:0]const u8, ?[*]const u8, usize) callconv(.c) void,
    lock_lua: *const fn () callconv(.c) void,
    unlock_lua: *const fn () callconv(.c) void,
    push_ptr: *const fn (?*lua.lua_State, usize) callconv(.c) c_int,
    try_read_ptr: *const fn (?*lua.lua_State, c_int, *usize) callconv(.c) c_int,
    try_read_bytes: *const fn (?*lua.lua_State, c_int, *?[*]const u8, *usize, *?*anyopaque) callconv(.c) c_int,
    free_bytes: *const fn (?*anyopaque) callconv(.c) void,
    register_reset_cb: *const fn (?ResetCbFn, ?*anyopaque) callconv(.c) c_int,
    register_handle: *const fn (?*lua.lua_State, ?[*:0]const u8, c_int, ?[*:0]const u8) callconv(.c) void,
};

pub const SplyraPluginMeta = extern struct {
    abi_version: u32,
    plugin_id: ?[*:0]const u8,
    module_name: ?[*:0]const u8,
    version: ?[*:0]const u8,
    description: ?[*:0]const u8,
};

pub const PluginInitFn = *const fn (?*lua.lua_State, *const SplyraHostApi, [*:0]const u8) callconv(.c) c_int;
pub const PluginMetaFn = *const fn () callconv(.c) ?*const SplyraPluginMeta;
pub const PluginManifestJsonFn = *const fn () callconv(.c) ?[*:0]const u8;
pub const PluginDeinitFn = *const fn () callconv(.c) void;

pub const ModuleKind = enum(u8) {
    native = 0,
    lua = 1,
    hybrid = 2,

    fn asString(self: ModuleKind) []const u8 {
        return switch (self) {
            .native => "native",
            .lua => "lua",
            .hybrid => "hybrid",
        };
    }

    fn fromString(s: []const u8) ModuleKind {
        if (std.ascii.eqlIgnoreCase(s, "lua")) return .lua;
        if (std.ascii.eqlIgnoreCase(s, "hybrid")) return .hybrid;
        return .native;
    }
};

pub const MODE_SANDBOX: u8 = 1 << 0;
pub const MODE_INJECT: u8 = 1 << 1;

// ==================== Host ABI 回调实现 ====================

fn hostLuaLGetMetatable(L: ?*lua.lua_State, tname: [*c]const u8) callconv(.c) void {
    lua.lua_getfield(L, lua.LUA_REGISTRYINDEX, tname);
}

fn hostLogMsg(level: c_int, tag_ptr: ?[*:0]const u8, msg_ptr: ?[*]const u8, len: usize) callconv(.c) void {
    const tag: [*:0]const u8 = tag_ptr orelse TAG;
    const msg: []const u8 = if (msg_ptr) |p| p[0..len] else "";
    const prio: c_int = switch (level) {
        0 => log.PRIO_DEBUG,
        1 => log.PRIO_INFO,
        2 => log.PRIO_WARN,
        3 => log.PRIO_ERROR,
        else => log.PRIO_INFO,
    };
    if (is_android) {
        log.printRaw(prio, tag, msg);
    }
}

fn hostLockLua() callconv(.c) void {
    lua_engine.lock();
}

fn hostUnlockLua() callconv(.c) void {
    lua_engine.unlock();
}

fn hostPushPtr(L: ?*lua.lua_State, addr: usize) callconv(.c) c_int {
    return helpers.pushPtr(L, addr);
}

fn hostTryReadPtr(L: ?*lua.lua_State, idx: c_int, out_addr: *usize) callconv(.c) c_int {
    if (helpers.checkAddr(L, idx)) |addr| {
        out_addr.* = addr;
        return 1;
    }
    return 0;
}

const OwnedBytesBox = struct {
    buf: []u8,
};

fn hostTryReadBytes(
    L: ?*lua.lua_State,
    idx: c_int,
    out_ptr: *?[*]const u8,
    out_len: *usize,
    out_handle: *?*anyopaque,
) callconv(.c) c_int {
    const bv = helpers.tryBytes(L, idx, alloc) orelse {
        out_ptr.* = null;
        out_len.* = 0;
        out_handle.* = null;
        return 0;
    };
    out_ptr.* = if (bv.data.len > 0) bv.data.ptr else null;
    out_len.* = bv.data.len;
    if (bv.owned) |owned| {
        const box = alloc.create(OwnedBytesBox) catch {
            alloc.free(owned);
            out_ptr.* = null;
            out_len.* = 0;
            out_handle.* = null;
            return 0;
        };
        box.* = .{ .buf = owned };
        out_handle.* = @ptrCast(box);
    } else {
        out_handle.* = null;
    }
    return 1;
}

fn hostFreeBytes(handle: ?*anyopaque) callconv(.c) void {
    const h = handle orelse return;
    const box: *OwnedBytesBox = @ptrCast(@alignCast(h));
    alloc.free(box.buf);
    alloc.destroy(box);
}

const ResetEntry = struct {
    cb: ResetCbFn,
    user: ?*anyopaque,
};

const MAX_RESET_CBS = 64;
var g_reset_lock: sync.SpinLock = .{};
var g_reset_cbs: [MAX_RESET_CBS]?ResetEntry = @splat(null);
var g_reset_count: usize = 0;

fn hostRegisterResetCb(cb_opt: ?ResetCbFn, user: ?*anyopaque) callconv(.c) c_int {
    const cb = cb_opt orelse return 0;
    g_reset_lock.lock();
    defer g_reset_lock.unlock();
    if (g_reset_count >= MAX_RESET_CBS) return 0;
    g_reset_cbs[g_reset_count] = .{ .cb = cb, .user = user };
    g_reset_count += 1;
    return 1;
}

fn hostRegisterHandle(
    L: ?*lua.lua_State,
    kind_ptr: ?[*:0]const u8,
    handle_idx: c_int,
    target_ptr: ?[*:0]const u8,
) callconv(.c) void {
    const kind = kind_ptr orelse "plugin";
    const target: []const u8 = if (target_ptr) |p| std.mem.span(p) else "?";
    helpers.registerSessionResource(L, kind, handle_idx, target);
}

var g_host_api: SplyraHostApi = .{
    .abi_version = ABI_VERSION,
    .struct_size = @sizeOf(SplyraHostApi),
    .splyra_version = SPLYRA_VERSION_Z,
    .runtime_mode = RUNTIME_INJECT,

    .lua_gettop = lua.lua_gettop,
    .lua_settop = lua.lua_settop,
    .lua_pushvalue = lua.lua_pushvalue,
    .lua_remove = lua.lua_remove,
    .lua_type = lua.lua_type,
    .lua_typename = lua.lua_typename,

    .lua_pushnil = lua.lua_pushnil,
    .lua_pushboolean = lua.lua_pushboolean,
    .lua_pushinteger = lua.lua_pushinteger,
    .lua_pushnumber = lua.lua_pushnumber,
    .lua_pushlstring = lua.lua_pushlstring,
    .lua_pushstring = lua.lua_pushstring,
    .lua_pushlightuserdata = lua.lua_pushlightuserdata,
    .lua_pushcclosure = lua.lua_pushcclosure,

    .lua_toboolean = lua.lua_toboolean,
    .lua_tointeger = lua.lua_tointeger,
    .lua_tonumber = lua.lua_tonumber,
    .lua_tolstring = lua.lua_tolstring,
    .lua_touserdata = lua.lua_touserdata,

    .lua_createtable = lua.lua_createtable,
    .lua_gettable = lua.lua_gettable,
    .lua_settable = lua.lua_settable,
    .lua_getfield = lua.lua_getfield,
    .lua_setfield = lua.lua_setfield,
    .lua_rawget = lua.lua_rawget,
    .lua_rawset = lua.lua_rawset,
    .lua_rawgeti = lua.lua_rawgeti,
    .lua_rawseti = lua.lua_rawseti,
    .lua_next = lua.lua_next,
    .lua_objlen = lua.lua_objlen,

    .lua_newuserdata = lua.lua_newuserdata,
    .luaL_newmetatable = lua.luaL_newmetatable,
    .luaL_getmetatable = hostLuaLGetMetatable,
    .lua_setmetatable = lua.lua_setmetatable,
    .lua_getmetatable = lua.lua_getmetatable,
    .luaL_checkudata = lua.luaL_checkudata,
    .luaL_testudata = lua.luaL_testudata,

    .luaL_ref = lua.luaL_ref,
    .luaL_unref = lua.luaL_unref,
    .lua_pcall = lua.lua_pcall,
    .lua_error = lua.lua_error,
    .luaL_error = lua.luaL_error,

    .log_msg = hostLogMsg,
    .lock_lua = hostLockLua,
    .unlock_lua = hostUnlockLua,
    .push_ptr = hostPushPtr,
    .try_read_ptr = hostTryReadPtr,
    .try_read_bytes = hostTryReadBytes,
    .free_bytes = hostFreeBytes,
    .register_reset_cb = hostRegisterResetCb,
    .register_handle = hostRegisterHandle,
};

// ==================== 搜索路径与已加载插件状态 ====================

const MAX_PLUGINS = 64;
const BUILTIN_PLUGIN_NAMES = [_][]const u8{ "Emu", "Ebpf", "Trace" };

const PluginRecord = struct {
    in_use: bool = false,
    loaded: bool = false,
    available: bool = false,
    enabled: bool = true,
    preload: bool = true,
    from_manifest: bool = false,
    kind: ModuleKind = .native,
    modes_mask: u8 = MODE_SANDBOX | MODE_INJECT,
    abi_version: u32 = ABI_VERSION,
    mod_buf: [64]u8 = @splat(0),
    mod_len: usize = 0,
    id_buf: [128]u8 = @splat(0),
    id_len: usize = 0,
    ver_buf: [32]u8 = @splat(0),
    ver_len: usize = 0,
    desc_buf: [160]u8 = @splat(0),
    desc_len: usize = 0,
    path_buf: [512]u8 = @splat(0),
    path_len: usize = 0,
    lua_entry_buf: [512]u8 = @splat(0),
    lua_entry_len: usize = 0,
    lua_wrapper_buf: [512]u8 = @splat(0),
    lua_wrapper_len: usize = 0,
    install_dir_buf: [512]u8 = @splat(0),
    install_dir_len: usize = 0,
    assets_dir_buf: [512]u8 = @splat(0),
    assets_dir_len: usize = 0,
    config_path_buf: [512]u8 = @splat(0),
    config_path_len: usize = 0,
    err_buf: [192]u8 = @splat(0),
    err_len: usize = 0,
    dl_handle: ?*anyopaque = null,
    deinit_fn: ?PluginDeinitFn = null,

    fn modName(self: *const PluginRecord) []const u8 {
        return self.mod_buf[0..self.mod_len];
    }
    fn pluginId(self: *const PluginRecord) []const u8 {
        return self.id_buf[0..self.id_len];
    }
    fn version(self: *const PluginRecord) []const u8 {
        return self.ver_buf[0..self.ver_len];
    }
    fn description(self: *const PluginRecord) []const u8 {
        return self.desc_buf[0..self.desc_len];
    }
    fn path(self: *const PluginRecord) []const u8 {
        return self.path_buf[0..self.path_len];
    }
    fn luaEntry(self: *const PluginRecord) []const u8 {
        return self.lua_entry_buf[0..self.lua_entry_len];
    }
    fn luaWrapper(self: *const PluginRecord) []const u8 {
        return self.lua_wrapper_buf[0..self.lua_wrapper_len];
    }
    fn installDir(self: *const PluginRecord) []const u8 {
        return self.install_dir_buf[0..self.install_dir_len];
    }
    fn assetsDir(self: *const PluginRecord) []const u8 {
        return self.assets_dir_buf[0..self.assets_dir_len];
    }
    fn configPath(self: *const PluginRecord) []const u8 {
        return self.config_path_buf[0..self.config_path_len];
    }
    fn errMsg(self: *const PluginRecord) []const u8 {
        return self.err_buf[0..self.err_len];
    }
};

var g_state_lock: sync.SpinLock = .{};
var g_plugin_dir_buf: [512]u8 = @splat(0);
var g_plugin_dir_len: usize = 0;
var g_native_lib_dir_buf: [512]u8 = @splat(0);
var g_native_lib_dir_len: usize = 0;
var g_plugins: [MAX_PLUGINS]PluginRecord = @splat(.{});
var g_evict_mods: [MAX_PLUGINS][64]u8 = @splat(@splat(0));
var g_evict_lens: [MAX_PLUGINS]usize = @splat(0);
var g_evict_count: usize = 0;

fn copyToBuf(dst: []u8, src: []const u8) usize {
    const n = @min(src.len, dst.len);
    if (n > 0) @memcpy(dst[0..n], src[0..n]);
    return n;
}

pub fn setRuntimeMode(mode: u32) void {
    g_state_lock.lock();
    defer g_state_lock.unlock();
    g_host_api.runtime_mode = mode;
}

pub fn getRuntimeMode() u32 {
    g_state_lock.lock();
    defer g_state_lock.unlock();
    return g_host_api.runtime_mode;
}

pub fn setSearchDirs(plugin_dir: []const u8, native_lib_dir: []const u8) void {
    g_state_lock.lock();
    defer g_state_lock.unlock();
    g_plugin_dir_len = copyToBuf(&g_plugin_dir_buf, plugin_dir);
    g_native_lib_dir_len = copyToBuf(&g_native_lib_dir_buf, native_lib_dir);
}

fn findOrAllocRecordLocked(mod_name: []const u8) ?*PluginRecord {
    var empty: ?*PluginRecord = null;
    for (&g_plugins) |*rec| {
        if (rec.in_use) {
            if (std.mem.eql(u8, rec.modName(), mod_name)) return rec;
        } else if (empty == null) {
            empty = rec;
        }
    }
    if (empty) |rec| {
        rec.* = .{ .in_use = true };
        rec.mod_len = copyToBuf(&rec.mod_buf, mod_name);
        return rec;
    }
    return null;
}

fn makeDefaultSoName(mod_name: []const u8, out: *[128]u8) ?[]const u8 {
    if (mod_name.len == 0 or mod_name.len + 14 >= out.len) return null;
    @memcpy(out[0..10], "libsplyra_");
    var idx: usize = 10;
    for (mod_name) |ch| {
        out[idx] = std.ascii.toLower(ch);
        idx += 1;
    }
    @memcpy(out[idx..][0..3], ".so");
    idx += 3;
    return out[0..idx];
}

fn parseCustomModNameFromSo(filename: []const u8, out: *[64]u8) ?[]const u8 {
    if (!std.mem.startsWith(u8, filename, "libsplyra_")) return null;
    if (!std.mem.endsWith(u8, filename, ".so")) return null;
    const stem = filename[10 .. filename.len - 3];
    if (stem.len == 0 or stem.len > out.len) return null;
    for (stem, 0..) |ch, i| {
        if (i == 0) {
            out[i] = std.ascii.toUpper(ch);
        } else {
            out[i] = ch;
        }
    }
    return out[0..stem.len];
}

fn fileExistsZ(path_z: [*:0]const u8) bool {
    const rc = std.os.linux.access(path_z, 0);
    return std.os.linux.errno(rc) == .SUCCESS;
}

fn dlopenZ(path_z: [*:0]const u8) ?*anyopaque {
    if (!is_android) return null;
    return bionic.dlopen(path_z, bionic.RTLD_NOW | bionic.RTLD_LOCAL);
}

fn dlsymZ(handle: ?*anyopaque, sym: [*:0]const u8) ?*anyopaque {
    if (!is_android) return null;
    return bionic.dlsym(handle, sym);
}

fn dlcloseHandle(handle: ?*anyopaque) void {
    if (!is_android) return;
    if (handle) |h| _ = bionic.dlclose(h);
}

fn resolvePluginSoPath(mod_name: []const u8, explicit_path: ?[]const u8, out_buf: *[512:0]u8) ?[*:0]const u8 {
    if (explicit_path) |ep| {
        if (ep.len == 0 or ep.len >= out_buf.len) return null;
        @memcpy(out_buf[0..ep.len], ep);
        out_buf[ep.len] = 0;
        return @ptrCast(out_buf);
    }

    var lib_buf: [128]u8 = undefined;
    const lib_name = makeDefaultSoName(mod_name, &lib_buf) orelse return null;

    g_state_lock.lock();
    var pdir_copy: [512]u8 = undefined;
    var ndir_copy: [512]u8 = undefined;
    const pdir_len = copyToBuf(&pdir_copy, g_plugin_dir_buf[0..g_plugin_dir_len]);
    const ndir_len = copyToBuf(&ndir_copy, g_native_lib_dir_buf[0..g_native_lib_dir_len]);
    g_state_lock.unlock();

    const pdir = pdir_copy[0..pdir_len];
    const ndir = ndir_copy[0..ndir_len];

    if (pdir.len > 0) {
        if (std.fmt.bufPrint(out_buf, "{s}/{s}", .{ pdir, lib_name })) |slice| {
            out_buf[slice.len] = 0;
            const z: [*:0]const u8 = @ptrCast(out_buf);
            if (fileExistsZ(z)) return z;
        } else |_| {}
    }

    if (ndir.len > 0) {
        if (std.fmt.bufPrint(out_buf, "{s}/{s}", .{ ndir, lib_name })) |slice| {
            out_buf[slice.len] = 0;
            const z: [*:0]const u8 = @ptrCast(out_buf);
            if (fileExistsZ(z)) return z;
        } else |_| {}
    }

    return null;
}

// ==================== 优雅降级桩表 ====================

fn l_stub_unavailable_fn(L: ?*lua.lua_State) callconv(.c) c_int {
    lua.lua_pushnil(L);
    lua.lua_pushvalue(L, lua.lua_upvalueindex(1));
    return 2;
}

fn l_stub_index(L: ?*lua.lua_State) callconv(.c) c_int {
    // 返回统一的“返回 (nil, err)”闭包装饰方法，调用任意不存在的 API 都不会崩溃
    lua.lua_pushvalue(L, lua.lua_upvalueindex(1));
    lua.lua_pushcclosure(L, l_stub_unavailable_fn, 1);
    return 1;
}

fn l_stub_is_available(L: ?*lua.lua_State) callconv(.c) c_int {
    lua.lua_pushboolean(L, 0);
    lua.lua_pushvalue(L, lua.lua_upvalueindex(1));
    return 2;
}

fn pushUnavailableStub(L: ?*lua.lua_State, mod_name: []const u8, err_msg: []const u8) c_int {
    var msg_buf: [256]u8 = undefined;
    const full_msg = std.fmt.bufPrint(&msg_buf, "plugin '{s}' unavailable: {s}", .{ mod_name, err_msg }) catch err_msg;

    lua.lua_createtable(L, 0, 4);
    const tbl = lua.lua_gettop(L);

    lua.lua_pushboolean(L, 0);
    lua.lua_setfield(L, tbl, "available");

    lua.lua_pushlstring(L, full_msg.ptr, full_msg.len);
    lua.lua_setfield(L, tbl, "error");

    lua.lua_pushlstring(L, full_msg.ptr, full_msg.len);
    lua.lua_pushcclosure(L, l_stub_is_available, 1);
    lua.lua_setfield(L, tbl, "isAvailable");

    lua.lua_createtable(L, 0, 1);
    lua.lua_pushlstring(L, full_msg.ptr, full_msg.len);
    lua.lua_pushcclosure(L, l_stub_index, 1);
    lua.lua_setfield(L, -2, "__index");
    _ = lua.lua_setmetatable(L, tbl);
    return 1;
}

fn recordLoadFailure(mod_name: []const u8, so_path: []const u8, err_msg: []const u8) void {
    g_state_lock.lock();
    defer g_state_lock.unlock();
    if (findOrAllocRecordLocked(mod_name)) |rec| {
        rec.loaded = false;
        rec.available = false;
        rec.path_len = copyToBuf(&rec.path_buf, so_path);
        rec.err_len = copyToBuf(&rec.err_buf, err_msg);
    }
}

fn recordLoadSuccess(
    mod_name: []const u8,
    so_path: []const u8,
    meta: ?*const SplyraPluginMeta,
    handle: ?*anyopaque,
    deinit_fn: ?PluginDeinitFn,
) void {
    g_state_lock.lock();
    defer g_state_lock.unlock();
    if (findOrAllocRecordLocked(mod_name)) |rec| {
        rec.loaded = true;
        rec.available = true;
        rec.path_len = copyToBuf(&rec.path_buf, so_path);
        rec.err_len = 0;
        rec.dl_handle = handle;
        rec.deinit_fn = deinit_fn;
        if (meta) |m| {
            rec.abi_version = m.abi_version;
            if (m.plugin_id) |pid| rec.id_len = copyToBuf(&rec.id_buf, std.mem.span(pid));
            if (m.version) |ver| rec.ver_len = copyToBuf(&rec.ver_buf, std.mem.span(ver));
            if (m.description) |desc| rec.desc_len = copyToBuf(&rec.desc_buf, std.mem.span(desc));
        } else {
            rec.abi_version = ABI_VERSION;
            rec.id_len = copyToBuf(&rec.id_buf, mod_name);
        }
    }
}

fn markNativePluginInLua(L: ?*lua.lua_State, mod_name: []const u8) void {
    const top = lua.lua_gettop(L);
    defer lua.lua_settop(L, top);

    _ = lua.lua_getglobal(L, "Splyra");
    if (!lua.lua_istable(L, -1)) return;

    lua.lua_getfield(L, -1, "_nativePluginMods");
    if (!lua.lua_istable(L, -1)) {
        lua.lua_pop(L, 1);
        lua.lua_createtable(L, 0, 8);
        lua.lua_pushvalue(L, -1);
        lua.lua_setfield(L, -3, "_nativePluginMods");
    }
    lua.lua_pushlstring(L, mod_name.ptr, mod_name.len);
    lua.lua_pushboolean(L, 1);
    lua.lua_rawset(L, -3);
}

fn readFileAlloc(file_path: []const u8, max_bytes: usize) ?[]u8 {
    if (file_path.len == 0 or file_path.len >= 511) return null;
    var pz: [512:0]u8 = @splat(0);
    @memcpy(pz[0..file_path.len], file_path);
    pz[file_path.len] = 0;

    const open_rc = std.os.linux.openat(
        std.os.linux.AT.FDCWD,
        @ptrCast(&pz),
        .{ .ACCMODE = .RDONLY, .CLOEXEC = true },
        0,
    );
    if (std.os.linux.errno(open_rc) != .SUCCESS) return null;
    const fd: i32 = @intCast(open_rc);
    defer _ = std.os.linux.close(fd);

    var out: std.ArrayList(u8) = .empty;
    var chunk: [8192]u8 = undefined;
    while (true) {
        const n = std.os.linux.read(fd, &chunk, chunk.len);
        const err = std.os.linux.errno(n);
        if (err == .INTR) continue;
        if (err != .SUCCESS) {
            out.deinit(alloc);
            return null;
        }
        if (n == 0) break;
        if (out.items.len + n > max_bytes) {
            out.deinit(alloc);
            return null;
        }
        out.appendSlice(alloc, chunk[0..n]) catch {
            out.deinit(alloc);
            return null;
        };
    }
    return out.toOwnedSlice(alloc) catch null;
}

fn isBuiltinName(name: []const u8) bool {
    for (BUILTIN_PLUGIN_NAMES) |b| {
        if (std.mem.eql(u8, b, name)) return true;
    }
    return false;
}

fn pushPluginContextTable(L: ?*lua.lua_State, rec: *const PluginRecord) void {
    lua.lua_createtable(L, 0, 5);
    const tbl = lua.lua_gettop(L);

    const pid = if (rec.id_len > 0) rec.pluginId() else rec.modName();
    lua.lua_pushlstring(L, pid.ptr, pid.len);
    lua.lua_setfield(L, tbl, "pluginId");

    const mod_s = rec.modName();
    lua.lua_pushlstring(L, mod_s.ptr, mod_s.len);
    lua.lua_setfield(L, tbl, "module");

    const idir = rec.installDir();
    lua.lua_pushlstring(L, idir.ptr, idir.len);
    lua.lua_setfield(L, tbl, "installDir");

    const adir = rec.assetsDir();
    lua.lua_pushlstring(L, adir.ptr, adir.len);
    lua.lua_setfield(L, tbl, "assetsDir");

    const cpath = rec.configPath();
    lua.lua_pushlstring(L, cpath.ptr, cpath.len);
    lua.lua_setfield(L, tbl, "configPath");
}

fn jsonString(obj: std.json.ObjectMap, key: []const u8) []const u8 {
    const val = obj.get(key) orelse return "";
    return switch (val) {
        .string => |s| s,
        else => "",
    };
}

fn jsonBool(obj: std.json.ObjectMap, key: []const u8, default_val: bool) bool {
    const val = obj.get(key) orelse return default_val;
    return switch (val) {
        .bool => |b| b,
        else => default_val,
    };
}

fn jsonU32(obj: std.json.ObjectMap, key: []const u8, default_val: u32) u32 {
    const val = obj.get(key) orelse return default_val;
    return switch (val) {
        .integer => |i| if (i > 0) @intCast(@min(i, std.math.maxInt(u32))) else default_val,
        else => default_val,
    };
}

fn jsonModesMask(obj: std.json.ObjectMap) u8 {
    const val = obj.get("modes") orelse return MODE_SANDBOX | MODE_INJECT;
    const arr = switch (val) {
        .array => |a| a.items,
        else => return MODE_SANDBOX | MODE_INJECT,
    };
    var mask: u8 = 0;
    for (arr) |item| {
        if (item == .string) {
            if (std.ascii.eqlIgnoreCase(item.string, "sandbox")) mask |= MODE_SANDBOX;
            if (std.ascii.eqlIgnoreCase(item.string, "inject")) mask |= MODE_INJECT;
        }
    }
    return if (mask == 0) MODE_SANDBOX else mask;
}

fn queueEvictLocked(mod_name: []const u8) void {
    if (mod_name.len == 0 or mod_name.len > 64) return;
    if (g_evict_count >= MAX_PLUGINS) return;
    g_evict_lens[g_evict_count] = copyToBuf(&g_evict_mods[g_evict_count], mod_name);
    g_evict_count += 1;
}

/// 同步宿主解析好的 Plugin Protocol v1 模块清单（纯 Lua / Native / Hybrid）
pub fn syncManifestsJson(json_bytes: []const u8) void {
    if (json_bytes.len == 0) return;
    var parsed = std.json.parseFromSlice(std.json.Value, alloc, json_bytes, .{
        .ignore_unknown_fields = true,
    }) catch return;
    defer parsed.deinit();

    const arr = switch (parsed.value) {
        .array => |a| a.items,
        else => return,
    };

    var seen_flags: [MAX_PLUGINS]bool = @splat(false);

    g_state_lock.lock();
    defer g_state_lock.unlock();

    for (arr) |item| {
        const obj = switch (item) {
            .object => |o| o,
            else => continue,
        };
        const mod_name = jsonString(obj, "module");
        if (mod_name.len == 0 or mod_name.len > 64) continue;
        const rec = findOrAllocRecordLocked(mod_name) orelse continue;
        const rec_idx = (@intFromPtr(rec) - @intFromPtr(&g_plugins[0])) / @sizeOf(PluginRecord);
        if (rec_idx < MAX_PLUGINS) seen_flags[rec_idx] = true;

        const new_so = jsonString(obj, "soPath");
        const new_enabled = jsonBool(obj, "enabled", true);
        const new_kind = ModuleKind.fromString(jsonString(obj, "kind"));
        const new_modes_mask = jsonModesMask(obj);
        const same_loaded_native = rec.loaded and rec.enabled and new_enabled and
            rec.kind == new_kind and rec.modes_mask == new_modes_mask and
            (new_kind == .lua or std.mem.eql(u8, rec.path(), new_so));

        if (new_enabled != rec.enabled or rec.modes_mask != new_modes_mask) {
            queueEvictLocked(mod_name);
        }
        if (!same_loaded_native and rec.loaded) {
            rec.loaded = false;
            rec.available = false;
            queueEvictLocked(mod_name);
        }

        rec.from_manifest = true;
        rec.enabled = new_enabled;
        rec.preload = jsonBool(obj, "preload", true);
        rec.kind = new_kind;
        rec.modes_mask = new_modes_mask;
        rec.abi_version = jsonU32(obj, "abiVersion", ABI_VERSION);

        const pid = jsonString(obj, "pluginId");
        rec.id_len = copyToBuf(&rec.id_buf, if (pid.len > 0) pid else mod_name);
        rec.ver_len = copyToBuf(&rec.ver_buf, jsonString(obj, "version"));
        rec.desc_len = copyToBuf(&rec.desc_buf, jsonString(obj, "description"));
        rec.path_len = copyToBuf(&rec.path_buf, new_so);
        rec.lua_entry_len = copyToBuf(&rec.lua_entry_buf, jsonString(obj, "luaEntry"));
        rec.lua_wrapper_len = copyToBuf(&rec.lua_wrapper_buf, jsonString(obj, "luaWrapper"));
        rec.install_dir_len = copyToBuf(&rec.install_dir_buf, jsonString(obj, "installDir"));
        rec.assets_dir_len = copyToBuf(&rec.assets_dir_buf, jsonString(obj, "assetsDir"));
        rec.config_path_len = copyToBuf(&rec.config_path_buf, jsonString(obj, "configPath"));
        if (!new_enabled) {
            rec.err_len = copyToBuf(&rec.err_buf, "plugin is disabled");
        } else if (!same_loaded_native) {
            rec.err_len = 0;
        }
    }

    // Remove stale manifest-driven entries that were uninstalled
    for (&g_plugins, 0..) |*rec, i| {
        if (!rec.in_use or !rec.from_manifest or seen_flags[i]) continue;
        const mname = rec.modName();
        queueEvictLocked(mname);
        if (isBuiltinName(mname)) {
            rec.from_manifest = false;
            rec.enabled = true;
            rec.kind = .native;
            rec.modes_mask = MODE_SANDBOX | MODE_INJECT;
            rec.loaded = false;
            rec.available = false;
            rec.path_len = 0;
            rec.lua_entry_len = 0;
            rec.lua_wrapper_len = 0;
            rec.install_dir_len = 0;
            rec.assets_dir_len = 0;
            rec.config_path_len = 0;
            rec.id_len = 0;
            rec.ver_len = 0;
            rec.desc_len = 0;
            rec.err_len = 0;
        } else {
            rec.* = .{};
        }
    }
}

/// 刷新当前 Lua 状态中的 `package.preload` 注册，并驱逐被禁用/卸载的模块缓存
pub fn refreshLuaPreloads(L: ?*lua.lua_State) void {
    const top = lua.lua_gettop(L);
    defer lua.lua_settop(L, top);

    _ = lua.lua_getglobal(L, "package");
    if (!lua.lua_istable(L, -1)) return;
    const pkg_idx = lua.lua_gettop(L);
    lua.lua_getfield(L, pkg_idx, "preload");
    if (!lua.lua_istable(L, -1)) return;
    const preload_idx = lua.lua_gettop(L);
    lua.lua_getfield(L, pkg_idx, "loaded");
    const loaded_idx = if (lua.lua_istable(L, -1)) lua.lua_gettop(L) else 0;

    g_state_lock.lock();
    const snapshot = g_plugins;
    const evict_n = g_evict_count;
    const evict_copy = g_evict_mods;
    const evict_lens_copy = g_evict_lens;
    g_evict_count = 0;
    g_state_lock.unlock();

    if (loaded_idx != 0) {
        for (0..evict_n) |i| {
            const name = evict_copy[i][0..evict_lens_copy[i]];
            lua.lua_pushlstring(L, name.ptr, name.len);
            lua.lua_pushnil(L);
            lua.lua_rawset(L, loaded_idx);
        }
    }

    for (&snapshot) |*rec| {
        if (!rec.in_use) continue;
        if (!rec.preload and rec.from_manifest) continue;
        const mname = rec.modName();
        if (mname.len == 0 or mname.len >= 64) continue;
        lua.lua_pushlstring(L, mname.ptr, mname.len);
        lua.lua_pushcfunction(L, l_plugin_preload_loader);
        lua.lua_rawset(L, preload_idx);
    }
}

fn loadLuaChunkFile(L: ?*lua.lua_State, file_path: []const u8, nargs: c_int) ?[]const u8 {
    const bytes = readFileAlloc(file_path, 4 * 1024 * 1024) orelse return "cannot read Lua plugin script";
    defer alloc.free(bytes);

    var chunk_buf: [520:0]u8 = @splat(0);
    const cn = @min(file_path.len, chunk_buf.len - 2);
    chunk_buf[0] = '@';
    if (cn > 0) @memcpy(chunk_buf[1..][0..cn], file_path[0..cn]);
    chunk_buf[1 + cn] = 0;

    const load_rc = lua.luaL_loadbuffer(L, bytes.ptr, bytes.len, @ptrCast(&chunk_buf));
    if (load_rc != lua.LUA_OK) {
        var elen: usize = 0;
        const ep = lua.lua_tolstring(L, -1, &elen);
        lua.lua_pop(L, 1);
        return if (ep != null and elen > 0) ep[0..@min(elen, 180)] else "Lua syntax error in plugin";
    }

    // Move loaded chunk below nargs
    if (nargs > 0) {
        lua.lua_insert(L, -(nargs + 1));
    }

    if (lua.lua_pcall(L, nargs, 1, 0) != lua.LUA_OK) {
        var elen: usize = 0;
        const ep = lua.lua_tolstring(L, -1, &elen);
        lua.lua_pop(L, 1);
        return if (ep != null and elen > 0) ep[0..@min(elen, 180)] else "Lua runtime error in plugin";
    }
    return null;
}

fn loadPluginAndPush(L: ?*lua.lua_State, mod_name: []const u8, explicit_path: ?[]const u8) c_int {
    var mod_z: [65:0]u8 = @splat(0);
    if (mod_name.len == 0 or mod_name.len > 64) {
        return pushUnavailableStub(L, mod_name, "invalid module name");
    }
    @memcpy(mod_z[0..mod_name.len], mod_name);
    mod_z[mod_name.len] = 0;

    // Snapshot manifest record if present
    var rec_snap: PluginRecord = .{};
    var has_manifest = false;
    g_state_lock.lock();
    for (&g_plugins) |*rec| {
        if (rec.in_use and std.mem.eql(u8, rec.modName(), mod_name)) {
            rec_snap = rec.*;
            has_manifest = rec.from_manifest;
            break;
        }
    }
    g_state_lock.unlock();

    if (explicit_path == null and has_manifest) {
        if (!rec_snap.enabled) {
            recordLoadFailure(mod_name, rec_snap.path(), "plugin is disabled");
            return pushUnavailableStub(L, mod_name, "plugin is disabled");
        }
        const cur_mode_bit: u8 = if (getRuntimeMode() == RUNTIME_SANDBOX) MODE_SANDBOX else MODE_INJECT;
        if ((rec_snap.modes_mask & cur_mode_bit) == 0) {
            const msg = "plugin does not support current runtime mode";
            recordLoadFailure(mod_name, rec_snap.path(), msg);
            return pushUnavailableStub(L, mod_name, msg);
        }

        // Pure-Lua plugin module
        if (rec_snap.kind == .lua) {
            const entry_path = rec_snap.luaEntry();
            if (entry_path.len == 0) {
                recordLoadFailure(mod_name, "", "missing lua entry path");
                return pushUnavailableStub(L, mod_name, "missing lua entry path");
            }
            const top_before = lua.lua_gettop(L);
            pushPluginContextTable(L, &rec_snap);
            if (loadLuaChunkFile(L, entry_path, 1)) |err_msg| {
                lua.lua_settop(L, top_before);
                recordLoadFailure(mod_name, entry_path, err_msg);
                return pushUnavailableStub(L, mod_name, err_msg);
            }
            if (lua.lua_isnil(L, -1)) {
                lua.lua_pop(L, 1);
                lua.lua_createtable(L, 0, 1);
                lua.lua_pushboolean(L, 1);
                lua.lua_setfield(L, -2, "available");
            }
            g_state_lock.lock();
            if (findOrAllocRecordLocked(mod_name)) |rec| {
                rec.loaded = true;
                rec.available = true;
                rec.path_len = copyToBuf(&rec.path_buf, entry_path);
                rec.err_len = 0;
            }
            g_state_lock.unlock();
            return 1;
        }
    }

    const manifest_so: ?[]const u8 = if (explicit_path != null)
        explicit_path
    else if (has_manifest and rec_snap.path_len > 0)
        rec_snap.path()
    else
        null;

    var path_buf: [512:0]u8 = @splat(0);
    const path_z = resolvePluginSoPath(mod_name, manifest_so, &path_buf) orelse {
        const msg = if (explicit_path != null) "explicit plugin path invalid or not found" else "plugin .so not installed";
        recordLoadFailure(mod_name, manifest_so orelse "", msg);
        return pushUnavailableStub(L, mod_name, msg);
    };
    const path_slice = std.mem.span(path_z);

    const handle = dlopenZ(path_z) orelse {
        const dl_err: []const u8 = if (is_android and bionic.dlerror() != null)
            std.mem.span(bionic.dlerror().?)
        else
            "dlopen failed";
        recordLoadFailure(mod_name, path_slice, dl_err);
        return pushUnavailableStub(L, mod_name, dl_err);
    };

    const meta_sym = dlsymZ(handle, "splyra_plugin_meta");
    const meta_ptr: ?*const SplyraPluginMeta = if (meta_sym) |sym|
        @as(PluginMetaFn, @ptrCast(@alignCast(sym)))()
    else
        null;

    if (meta_ptr) |m| {
        if (m.abi_version != ABI_VERSION) {
            dlcloseHandle(handle);
            recordLoadFailure(mod_name, path_slice, "incompatible plugin ABI version");
            return pushUnavailableStub(L, mod_name, "incompatible plugin ABI version");
        }
    }

    const init_sym = dlsymZ(handle, "splyra_plugin_init") orelse {
        dlcloseHandle(handle);
        recordLoadFailure(mod_name, path_slice, "missing symbol splyra_plugin_init");
        return pushUnavailableStub(L, mod_name, "missing symbol splyra_plugin_init");
    };
    const init_fn: PluginInitFn = @ptrCast(@alignCast(init_sym));

    const deinit_sym = dlsymZ(handle, "splyra_plugin_deinit");
    const deinit_fn: ?PluginDeinitFn = if (deinit_sym) |sym| @ptrCast(@alignCast(sym)) else null;

    const top_before = lua.lua_gettop(L);
    const rc = init_fn(L, &g_host_api, @ptrCast(&mod_z));
    if (rc <= 0 or lua.lua_gettop(L) <= top_before or !lua.lua_istable(L, -1)) {
        lua.lua_settop(L, top_before);
        recordLoadFailure(mod_name, path_slice, "splyra_plugin_init returned failure");
        return pushUnavailableStub(L, mod_name, "splyra_plugin_init returned failure");
    }

    // Hybrid plugin: optionally invoke luaWrapper(nativeTable, ctxTable)
    if (has_manifest and rec_snap.kind == .hybrid and rec_snap.lua_wrapper_len > 0) {
        const native_idx = lua.lua_gettop(L);
        lua.lua_pushvalue(L, native_idx);
        pushPluginContextTable(L, &rec_snap);
        if (loadLuaChunkFile(L, rec_snap.luaWrapper(), 2)) |err_msg| {
            lua.lua_settop(L, native_idx);
            log.printRaw(log.PRIO_WARN, TAG, err_msg);
        } else if (lua.lua_isnil(L, -1)) {
            lua.lua_pop(L, 1); // keep original native table
        } else {
            lua.lua_remove(L, native_idx); // replace native table with wrapper result
        }
    }

    recordLoadSuccess(mod_name, path_slice, meta_ptr, handle, deinit_fn);
    markNativePluginInLua(L, mod_name);
    return 1;
}

fn l_plugin_preload_loader(L: ?*lua.lua_State) callconv(.c) c_int {
    var len: usize = 0;
    const name_ptr = lua.lua_tolstring(L, 1, &len);
    const mod_name = if (name_ptr != null and len > 0) name_ptr[0..len] else "";
    return loadPluginAndPush(L, mod_name, null);
}

fn l_splyra_load_plugin(L: ?*lua.lua_State) callconv(.c) c_int {
    var mod_len: usize = 0;
    const mod_ptr = lua.luaL_checklstring(L, 1, &mod_len);
    const mod_name = if (mod_len > 0) mod_ptr[0..mod_len] else "";

    var explicit: ?[]const u8 = null;
    if (lua.lua_gettop(L) >= 2 and lua.lua_type(L, 2) == lua.LUA_TSTRING) {
        var plen: usize = 0;
        const p_ptr = lua.lua_tolstring(L, 2, &plen);
        if (p_ptr != null and plen > 0) explicit = p_ptr[0..plen];
    }

    _ = loadPluginAndPush(L, mod_name, explicit);

    // 同步更新 package.loaded[modName]
    lua.lua_getfield(L, -1, "available");
    const avail = lua.lua_toboolean(L, -1) != 0;
    lua.lua_pop(L, 1);
    if (avail) {
        _ = lua.lua_getglobal(L, "package");
        lua.lua_getfield(L, -1, "loaded");
        lua.lua_pushlstring(L, mod_name.ptr, mod_name.len);
        lua.lua_pushvalue(L, -4);
        lua.lua_rawset(L, -3);
        lua.lua_pop(L, 2);
        return 1;
    }

    lua.lua_getfield(L, -1, "error");
    lua.lua_pushnil(L);
    lua.lua_pushvalue(L, -2);
    return 2;
}

fn l_splyra_plugins(L: ?*lua.lua_State) callconv(.c) c_int {
    g_state_lock.lock();
    var snapshot: [MAX_PLUGINS]PluginRecord = g_plugins;
    g_state_lock.unlock();

    lua.lua_createtable(L, 8, 0);
    const arr = lua.lua_gettop(L);
    var out_idx: c_int = 1;

    for (&snapshot) |*rec| {
        if (!rec.in_use) continue;
        lua.lua_createtable(L, 0, 8);
        const item = lua.lua_gettop(L);

        const mod_s = rec.modName();
        lua.lua_pushlstring(L, mod_s.ptr, mod_s.len);
        lua.lua_setfield(L, item, "module");

        const pid_s = if (rec.id_len > 0) rec.pluginId() else mod_s;
        lua.lua_pushlstring(L, pid_s.ptr, pid_s.len);
        lua.lua_setfield(L, item, "pluginId");

        const ver_s = rec.version();
        lua.lua_pushlstring(L, ver_s.ptr, ver_s.len);
        lua.lua_setfield(L, item, "version");

        const desc_s = rec.description();
        lua.lua_pushlstring(L, desc_s.ptr, desc_s.len);
        lua.lua_setfield(L, item, "description");

        lua.lua_pushinteger(L, @intCast(rec.abi_version));
        lua.lua_setfield(L, item, "abiVersion");

        lua.lua_pushboolean(L, if (rec.loaded) 1 else 0);
        lua.lua_setfield(L, item, "loaded");

        lua.lua_pushboolean(L, if (rec.available) 1 else 0);
        lua.lua_setfield(L, item, "available");

        const path_s = rec.path();
        if (path_s.len > 0) {
            lua.lua_pushlstring(L, path_s.ptr, path_s.len);
        } else {
            lua.lua_pushnil(L);
        }
        lua.lua_setfield(L, item, "path");

        const err_s = rec.errMsg();
        if (err_s.len > 0) {
            lua.lua_pushlstring(L, err_s.ptr, err_s.len);
        } else {
            lua.lua_pushnil(L);
        }
        lua.lua_setfield(L, item, "error");

        lua.lua_rawseti(L, arr, out_idx);
        out_idx += 1;
    }
    return 1;
}

fn l_splyra_runtime_mode(L: ?*lua.lua_State) callconv(.c) c_int {
    if (getRuntimeMode() == RUNTIME_SANDBOX) {
        lua.lua_pushstring(L, "sandbox");
    } else {
        lua.lua_pushstring(L, "inject");
    }
    return 1;
}

fn l_splyra_run_plugin_resets(L: ?*lua.lua_State) callconv(.c) c_int {
    runResetCallbacks();
    _ = L;
    return 0;
}

pub fn runResetCallbacks() void {
    var local: [MAX_RESET_CBS]?ResetEntry = @splat(null);
    var cnt: usize = 0;

    g_reset_lock.lock();
    cnt = g_reset_count;
    for (0..cnt) |i| {
        local[i] = g_reset_cbs[i];
        g_reset_cbs[i] = null;
    }
    g_reset_count = 0;
    g_reset_lock.unlock();

    var idx = cnt;
    while (idx > 0) {
        idx -= 1;
        if (local[idx]) |entry| {
            entry.cb(entry.user);
        }
    }
}

fn registerPreloadIfMissing(L: ?*lua.lua_State, preload_idx: c_int, mod_name: []const u8) void {
    if (mod_name.len == 0 or mod_name.len >= 64) return;
    lua.lua_pushlstring(L, mod_name.ptr, mod_name.len);
    lua.lua_rawget(L, preload_idx);
    const exists = !lua.lua_isnil(L, -1);
    lua.lua_pop(L, 1);
    if (exists) return;

    lua.lua_pushlstring(L, mod_name.ptr, mod_name.len);
    lua.lua_pushcfunction(L, l_plugin_preload_loader);
    lua.lua_rawset(L, preload_idx);

    g_state_lock.lock();
    defer g_state_lock.unlock();
    if (findOrAllocRecordLocked(mod_name)) |rec| {
        if (!rec.loaded and rec.path_len == 0) {
            var pbuf: [512:0]u8 = @splat(0);
            var lib_buf: [128]u8 = undefined;
            if (makeDefaultSoName(mod_name, &lib_buf)) |lib_name| {
                const pdir = g_plugin_dir_buf[0..g_plugin_dir_len];
                const ndir = g_native_lib_dir_buf[0..g_native_lib_dir_len];
                if (pdir.len > 0) {
                    if (std.fmt.bufPrint(&pbuf, "{s}/{s}", .{ pdir, lib_name })) |s| {
                        pbuf[s.len] = 0;
                        if (fileExistsZ(@ptrCast(&pbuf))) rec.path_len = copyToBuf(&rec.path_buf, s);
                    } else |_| {}
                }
                if (rec.path_len == 0 and ndir.len > 0) {
                    if (std.fmt.bufPrint(&pbuf, "{s}/{s}", .{ ndir, lib_name })) |s| {
                        pbuf[s.len] = 0;
                        if (fileExistsZ(@ptrCast(&pbuf))) rec.path_len = copyToBuf(&rec.path_buf, s);
                    } else |_| {}
                }
            }
        }
    }
}

const LinuxDirent64Prefix = extern struct {
    d_ino: u64,
    d_off: i64,
    d_reclen: u16,
    d_type: u8,
};

fn scanDirForPlugins(L: ?*lua.lua_State, preload_idx: c_int, dir_path: []const u8) void {
    if (dir_path.len == 0 or dir_path.len >= 510) return;
    var dir_z: [512:0]u8 = @splat(0);
    @memcpy(dir_z[0..dir_path.len], dir_path);
    dir_z[dir_path.len] = 0;

    const open_rc = std.os.linux.openat(
        std.os.linux.AT.FDCWD,
        @ptrCast(&dir_z),
        .{ .ACCMODE = .RDONLY, .DIRECTORY = true, .CLOEXEC = true },
        0,
    );
    if (std.os.linux.errno(open_rc) != .SUCCESS) return;
    const fd: i32 = @intCast(open_rc);
    defer _ = std.os.linux.close(fd);

    var buf: [4096]u8 align(8) = undefined;
    while (true) {
        const nread = std.os.linux.getdents64(fd, &buf, buf.len);
        const err = std.os.linux.errno(nread);
        if (err != .SUCCESS or nread == 0) break;
        var pos: usize = 0;
        while (pos + @sizeOf(LinuxDirent64Prefix) <= nread) {
            const hdr: *const LinuxDirent64Prefix = @ptrCast(@alignCast(&buf[pos]));
            if (hdr.d_reclen == 0 or pos + hdr.d_reclen > nread) break;
            const name_start = pos + 19; // offsetof(linux_dirent64, d_name)
            if (name_start < pos + hdr.d_reclen) {
                const raw_name = buf[name_start .. pos + hdr.d_reclen];
                const nul = std.mem.indexOfScalar(u8, raw_name, 0) orelse raw_name.len;
                const fname = raw_name[0..nul];
                var mod_buf: [64]u8 = undefined;
                if (parseCustomModNameFromSo(fname, &mod_buf)) |mod_name| {
                    registerPreloadIfMissing(L, preload_idx, mod_name);
                }
            }
            pos += hdr.d_reclen;
        }
    }
}

// ==================== Host Helper JNI 桥接（exports.helpers） ====================

var g_helper_bridge_lock: sync.SpinLock = .{};
var g_helper_vm: [*c]jni.JavaVM = null;
var g_helper_cls: jni.jclass = null;
var g_mid_helper_start: jni.jmethodID = null;
var g_mid_helper_stop: jni.jmethodID = null;
var g_mid_helper_list: jni.jmethodID = null;
var g_mid_helper_exec: jni.jmethodID = null;

fn clearHelperJniException(env: [*c]jni.JNIEnv) void {
    if (env.*.*.ExceptionCheck) |exc_check| {
        if (exc_check(env) != 0) {
            if (env.*.*.ExceptionClear) |exc_clear| exc_clear(env);
        }
    }
}

pub fn initHostHelperBridge(vm: [*c]jni.JavaVM, env: [*c]jni.JNIEnv, is_host_app: bool) void {
    if (vm == null or env == null or !is_host_app) return;
    const find_class = env.*.*.FindClass orelse return;
    const new_global_ref = env.*.*.NewGlobalRef orelse return;
    const get_static_method = env.*.*.GetStaticMethodID orelse return;

    const local_cls = find_class(env, "com/kulipai/splyra/runtime/PluginHelperManager");
    if (local_cls == null) {
        clearHelperJniException(env);
        return;
    }
    defer if (env.*.*.DeleteLocalRef) |del_ref| del_ref(env, local_cls);

    const mid_start = get_static_method(
        env,
        local_cls,
        "nativeBridgeStartHelper",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
    );
    const mid_stop = get_static_method(
        env,
        local_cls,
        "nativeBridgeStopHelper",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
    );
    const mid_list = get_static_method(
        env,
        local_cls,
        "nativeBridgeListHelpers",
        "()Ljava/lang/String;",
    );
    const mid_exec = get_static_method(
        env,
        local_cls,
        "nativeBridgeExecHelper",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;",
    );
    if (mid_start == null or mid_stop == null or mid_list == null or mid_exec == null) {
        clearHelperJniException(env);
        return;
    }

    const global_cls = new_global_ref(env, local_cls);
    if (global_cls == null) {
        clearHelperJniException(env);
        return;
    }

    g_helper_bridge_lock.lock();
    const old_cls = g_helper_cls;
    g_helper_vm = vm;
    g_helper_cls = global_cls;
    g_mid_helper_start = mid_start;
    g_mid_helper_stop = mid_stop;
    g_mid_helper_list = mid_list;
    g_mid_helper_exec = mid_exec;
    g_helper_bridge_lock.unlock();

    if (old_cls != null) {
        if (env.*.*.DeleteGlobalRef) |del_gref| del_gref(env, old_cls);
    }
}

fn acquireHelperBridgeEnv(vm: [*c]jni.JavaVM) ?[*c]jni.JNIEnv {
    if (vm == null) return null;
    const get_env = vm.*.*.GetEnv orelse return null;
    var raw_env: ?*anyopaque = null;
    if (get_env(vm, &raw_env, jni.JNI_VERSION_1_6) == jni.JNI_OK and raw_env != null) {
        return @as([*c]jni.JNIEnv, @ptrCast(@alignCast(raw_env.?)));
    }
    const attach = vm.*.*.AttachCurrentThreadAsDaemon orelse return null;
    var attached: [*c]jni.JNIEnv = null;
    if (attach(vm, &attached, null) == jni.JNI_OK and attached != null) {
        return attached;
    }
    return null;
}

fn copyJStringOwned(env: [*c]jni.JNIEnv, jstr: jni.jstring) ?[]u8 {
    if (jstr == null) return null;
    defer if (env.*.*.DeleteLocalRef) |del_ref| del_ref(env, jstr);
    const get_chars = env.*.*.GetStringUTFChars orelse return null;
    const rel_chars = env.*.*.ReleaseStringUTFChars orelse return null;
    const c_ptr = get_chars(env, jstr, null) orelse return null;
    defer rel_chars(env, jstr, c_ptr);
    const slice = std.mem.span(@as([*:0]const u8, @ptrCast(c_ptr)));
    return alloc.dupe(u8, slice) catch null;
}

fn buildArgsJsonFromLua(L: ?*lua.lua_State, idx: c_int) []u8 {
    if (lua.lua_gettop(L) < idx or !lua.lua_istable(L, idx)) {
        return alloc.dupe(u8, "[]") catch &.{};
    }
    var out: std.ArrayList(u8) = .empty;
    out.append(alloc, '[') catch return out.toOwnedSlice(alloc) catch &.{};
    const n: c_int = @intCast(lua.lua_objlen(L, idx));
    var first = true;
    var i: c_int = 1;
    while (i <= n) : (i += 1) {
        lua.lua_rawgeti(L, idx, i);
        var slen: usize = 0;
        const sptr = lua.lua_tolstring(L, -1, &slen);
        if (sptr != null) {
            if (!first) out.append(alloc, ',') catch {};
            first = false;
            writeJsonString(&out, alloc, sptr[0..slen]) catch {};
        }
        lua.lua_pop(L, 1);
    }
    out.append(alloc, ']') catch {};
    return out.toOwnedSlice(alloc) catch &.{};
}

fn pushJsonValueToLua(L: ?*lua.lua_State, val: std.json.Value) void {
    switch (val) {
        .null => lua.lua_pushnil(L),
        .bool => |b| lua.lua_pushboolean(L, if (b) 1 else 0),
        .integer => |n| lua.lua_pushinteger(L, @intCast(n)),
        .float => |f| lua.lua_pushnumber(L, f),
        .number_string => |s| lua.lua_pushlstring(L, s.ptr, s.len),
        .string => |s| lua.lua_pushlstring(L, s.ptr, s.len),
        .array => |arr| {
            lua.lua_createtable(L, @intCast(arr.items.len), 0);
            const t = lua.lua_gettop(L);
            for (arr.items, 0..) |item, i| {
                pushJsonValueToLua(L, item);
                lua.lua_rawseti(L, t, @intCast(i + 1));
            }
        },
        .object => |obj| {
            lua.lua_createtable(L, 0, @intCast(obj.count()));
            const t = lua.lua_gettop(L);
            var it = obj.iterator();
            while (it.next()) |entry| {
                lua.lua_pushlstring(L, entry.key_ptr.ptr, entry.key_ptr.len);
                pushJsonValueToLua(L, entry.value_ptr.*);
                lua.lua_rawset(L, t);
            }
        },
    }
}

fn callHelperBridgeStartStopExec(
    kind: enum { start, stop, exec },
    plugin_id: []const u8,
    helper_id: []const u8,
    args_json: []const u8,
    timeout_ms: i32,
) ?[]u8 {
    g_helper_bridge_lock.lock();
    const vm = g_helper_vm;
    const cls = g_helper_cls;
    const mid = switch (kind) {
        .start => g_mid_helper_start,
        .stop => g_mid_helper_stop,
        .exec => g_mid_helper_exec,
    };
    g_helper_bridge_lock.unlock();
    if (vm == null or cls == null or mid == null) return null;

    const env = acquireHelperBridgeEnv(vm) orelse return null;
    const new_str = env.*.*.NewStringUTF orelse return null;
    const call_static = env.*.*.CallStaticObjectMethodA orelse return null;

    const pid_z = alloc.dupeSentinel(u8, plugin_id, 0) catch return null;
    defer alloc.free(pid_z);
    const hid_z = alloc.dupeSentinel(u8, helper_id, 0) catch return null;
    defer alloc.free(hid_z);
    const jpid = new_str(env, pid_z.ptr);
    const jhid = new_str(env, hid_z.ptr);
    if (jpid == null or jhid == null) {
        clearHelperJniException(env);
        return null;
    }
    defer {
        if (env.*.*.DeleteLocalRef) |del_ref| {
            del_ref(env, jpid);
            del_ref(env, jhid);
        }
    }

    var jargs: jni.jstring = null;
    if (kind != .stop) {
        const args_z = alloc.dupeSentinel(u8, args_json, 0) catch return null;
        defer alloc.free(args_z);
        jargs = new_str(env, args_z.ptr);
        if (jargs == null) {
            clearHelperJniException(env);
            return null;
        }
    }
    defer if (jargs != null) {
        if (env.*.*.DeleteLocalRef) |del_ref| del_ref(env, jargs);
    };

    var jvals: [4]jni.jvalue = undefined;
    jvals[0] = .{ .l = jpid };
    jvals[1] = .{ .l = jhid };
    jvals[2] = .{ .l = jargs };
    jvals[3] = .{ .i = timeout_ms };

    const res_obj = call_static(env, cls, mid, &jvals);
    if (env.*.*.ExceptionCheck) |exc_check| {
        if (exc_check(env) != 0) {
            clearHelperJniException(env);
            return null;
        }
    }
    return copyJStringOwned(env, res_obj);
}

fn callHelperBridgeList() ?[]u8 {
    g_helper_bridge_lock.lock();
    const vm = g_helper_vm;
    const cls = g_helper_cls;
    const mid = g_mid_helper_list;
    g_helper_bridge_lock.unlock();
    if (vm == null or cls == null or mid == null) return null;

    const env = acquireHelperBridgeEnv(vm) orelse return null;
    const call_static = env.*.*.CallStaticObjectMethodA orelse return null;
    var empty: [1]jni.jvalue = undefined;
    const res_obj = call_static(env, cls, mid, &empty);
    if (env.*.*.ExceptionCheck) |exc_check| {
        if (exc_check(env) != 0) {
            clearHelperJniException(env);
            return null;
        }
    }
    return copyJStringOwned(env, res_obj);
}

fn l_splyra_start_helper(L: ?*lua.lua_State) callconv(.c) c_int {
    var plen: usize = 0;
    const pptr = lua.luaL_checklstring(L, 1, &plen);
    var hlen: usize = 0;
    const hptr = lua.luaL_checklstring(L, 2, &hlen);
    const args_json = buildArgsJsonFromLua(L, 3);
    defer if (args_json.len > 0) alloc.free(args_json);

    const raw = callHelperBridgeStartStopExec(.start, pptr[0..plen], hptr[0..hlen], args_json, 0) orelse {
        lua.lua_pushnil(L);
        lua.lua_pushstring(L, "helpers require Host Sandbox bridge");
        return 2;
    };
    defer alloc.free(raw);

    const parsed = std.json.parseFromSlice(std.json.Value, alloc, raw, .{ .ignore_unknown_fields = true }) catch {
        lua.lua_pushnil(L);
        lua.lua_pushstring(L, "invalid helper bridge response");
        return 2;
    };
    defer parsed.deinit();
    if (parsed.value != .object) {
        lua.lua_pushnil(L);
        lua.lua_pushstring(L, "unexpected helper bridge response");
        return 2;
    }
    const obj = parsed.value.object;
    if (jsonBool(obj, "ok", false)) {
        if (obj.get("helper")) |h| {
            pushJsonValueToLua(L, h);
        } else {
            lua.lua_createtable(L, 0, 0);
        }
        return 1;
    }
    const err = jsonString(obj, "error");
    lua.lua_pushnil(L);
    if (err.len > 0) lua.lua_pushlstring(L, err.ptr, err.len) else lua.lua_pushstring(L, "start helper failed");
    return 2;
}

fn l_splyra_stop_helper(L: ?*lua.lua_State) callconv(.c) c_int {
    var plen: usize = 0;
    const pptr = lua.luaL_checklstring(L, 1, &plen);
    var hlen: usize = 0;
    const hptr = lua.luaL_checklstring(L, 2, &hlen);

    const raw = callHelperBridgeStartStopExec(.stop, pptr[0..plen], hptr[0..hlen], "", 0) orelse {
        lua.lua_pushboolean(L, 0);
        lua.lua_pushstring(L, "helpers require Host Sandbox bridge");
        return 2;
    };
    defer alloc.free(raw);

    const parsed = std.json.parseFromSlice(std.json.Value, alloc, raw, .{ .ignore_unknown_fields = true }) catch {
        lua.lua_pushboolean(L, 0);
        lua.lua_pushstring(L, "invalid helper bridge response");
        return 2;
    };
    defer parsed.deinit();
    if (parsed.value == .object and jsonBool(parsed.value.object, "ok", false)) {
        lua.lua_pushboolean(L, 1);
        return 1;
    }
    const err = if (parsed.value == .object) jsonString(parsed.value.object, "error") else "";
    lua.lua_pushboolean(L, 0);
    if (err.len > 0) lua.lua_pushlstring(L, err.ptr, err.len) else lua.lua_pushstring(L, "helper not running");
    return 2;
}

fn l_splyra_helpers(L: ?*lua.lua_State) callconv(.c) c_int {
    const raw = callHelperBridgeList() orelse {
        lua.lua_createtable(L, 0, 0);
        return 1;
    };
    defer alloc.free(raw);

    const parsed = std.json.parseFromSlice(std.json.Value, alloc, raw, .{ .ignore_unknown_fields = true }) catch {
        lua.lua_createtable(L, 0, 0);
        return 1;
    };
    defer parsed.deinit();
    pushJsonValueToLua(L, parsed.value);
    return 1;
}

fn l_splyra_exec_helper(L: ?*lua.lua_State) callconv(.c) c_int {
    var plen: usize = 0;
    const pptr = lua.luaL_checklstring(L, 1, &plen);
    var hlen: usize = 0;
    const hptr = lua.luaL_checklstring(L, 2, &hlen);
    const args_json = buildArgsJsonFromLua(L, 3);
    defer if (args_json.len > 0) alloc.free(args_json);
    const timeout_ms: i32 = if (lua.lua_gettop(L) >= 4 and lua.lua_type(L, 4) == lua.LUA_TNUMBER)
        @intCast(lua.lua_tointeger(L, 4))
    else
        15000;

    const raw = callHelperBridgeStartStopExec(.exec, pptr[0..plen], hptr[0..hlen], args_json, timeout_ms) orelse {
        lua.lua_pushnil(L);
        lua.lua_pushstring(L, "helpers require Host Sandbox bridge");
        return 2;
    };
    defer alloc.free(raw);

    const parsed = std.json.parseFromSlice(std.json.Value, alloc, raw, .{ .ignore_unknown_fields = true }) catch {
        lua.lua_pushnil(L);
        lua.lua_pushstring(L, "invalid helper bridge response");
        return 2;
    };
    defer parsed.deinit();
    if (parsed.value == .object and jsonBool(parsed.value.object, "ok", false)) {
        const obj = parsed.value.object;
        const code_i = if (obj.get("exitCode")) |cv| switch (cv) {
            .integer => |n| @as(lua.lua_Integer, @intCast(n)),
            else => @as(lua.lua_Integer, 0),
        } else 0;
        const output = jsonString(obj, "output");
        lua.lua_pushinteger(L, code_i);
        lua.lua_pushlstring(L, output.ptr, output.len);
        return 2;
    }
    const err = if (parsed.value == .object) jsonString(parsed.value.object, "error") else "";
    lua.lua_pushnil(L);
    if (err.len > 0) lua.lua_pushlstring(L, err.ptr, err.len) else lua.lua_pushstring(L, "exec helper failed");
    return 2;
}

/// 在 LuaJIT 实例注册插件系统与懒加载器（同时供注入模式与 Host Sandbox 使用）
pub fn register(L: ?*lua.lua_State) void {
    const top = lua.lua_gettop(L);
    defer lua.lua_settop(L, top);

    _ = lua.lua_getglobal(L, "Splyra");
    if (lua.lua_istable(L, -1)) {
        const splyra_tbl = lua.lua_gettop(L);
        lua.lua_pushcfunction(L, l_splyra_plugins);
        lua.lua_setfield(L, splyra_tbl, "plugins");
        lua.lua_pushcfunction(L, l_splyra_load_plugin);
        lua.lua_setfield(L, splyra_tbl, "loadPlugin");
        lua.lua_pushcfunction(L, l_splyra_runtime_mode);
        lua.lua_setfield(L, splyra_tbl, "runtimeMode");
        lua.lua_pushcfunction(L, l_splyra_run_plugin_resets);
        lua.lua_setfield(L, splyra_tbl, "_runPluginResets");
        lua.lua_pushcfunction(L, l_splyra_start_helper);
        lua.lua_setfield(L, splyra_tbl, "startHelper");
        lua.lua_pushcfunction(L, l_splyra_stop_helper);
        lua.lua_setfield(L, splyra_tbl, "stopHelper");
        lua.lua_pushcfunction(L, l_splyra_helpers);
        lua.lua_setfield(L, splyra_tbl, "helpers");
        lua.lua_pushcfunction(L, l_splyra_exec_helper);
        lua.lua_setfield(L, splyra_tbl, "execHelper");
    }
    lua.lua_pop(L, 1);

    _ = lua.lua_getglobal(L, "package");
    if (!lua.lua_istable(L, -1)) return;
    lua.lua_getfield(L, -1, "preload");
    if (!lua.lua_istable(L, -1)) return;
    const preload_idx = lua.lua_gettop(L);

    for (BUILTIN_PLUGIN_NAMES) |name| {
        registerPreloadIfMissing(L, preload_idx, name);
    }

    g_state_lock.lock();
    var pdir_copy: [512]u8 = undefined;
    var ndir_copy: [512]u8 = undefined;
    const pdir_len = copyToBuf(&pdir_copy, g_plugin_dir_buf[0..g_plugin_dir_len]);
    const ndir_len = copyToBuf(&ndir_copy, g_native_lib_dir_buf[0..g_native_lib_dir_len]);
    g_state_lock.unlock();

    if (pdir_len > 0) scanDirForPlugins(L, preload_idx, pdir_copy[0..pdir_len]);
    if (ndir_len > 0) scanDirForPlugins(L, preload_idx, ndir_copy[0..ndir_len]);

    refreshLuaPreloads(L);
}

// ==================== Kotlin 插件管理页 JSON 工具 ====================

fn writeJsonString(out: *std.ArrayList(u8), a: std.mem.Allocator, s: []const u8) !void {
    try out.append(a, '"');
    for (s) |ch| {
        switch (ch) {
            '"' => try out.appendSlice(a, "\\\""),
            '\\' => try out.appendSlice(a, "\\\\"),
            '\n' => try out.appendSlice(a, "\\n"),
            '\r' => try out.appendSlice(a, "\\r"),
            '\t' => try out.appendSlice(a, "\\t"),
            else => {
                if (ch < 0x20) {
                    var buf: [6]u8 = undefined;
                    const esc = std.fmt.bufPrint(&buf, "\\u{x:0>4}", .{ch}) catch "\\u0020";
                    try out.appendSlice(a, esc);
                } else {
                    try out.append(a, ch);
                }
            },
        }
    }
    try out.append(a, '"');
}

fn scanDirNamesOnly(dir_path: []const u8) void {
    if (dir_path.len == 0 or dir_path.len >= 510) return;
    var dir_z: [512:0]u8 = @splat(0);
    @memcpy(dir_z[0..dir_path.len], dir_path);
    dir_z[dir_path.len] = 0;

    const open_rc = std.os.linux.openat(
        std.os.linux.AT.FDCWD,
        @ptrCast(&dir_z),
        .{ .ACCMODE = .RDONLY, .DIRECTORY = true, .CLOEXEC = true },
        0,
    );
    if (std.os.linux.errno(open_rc) != .SUCCESS) return;
    const fd: i32 = @intCast(open_rc);
    defer _ = std.os.linux.close(fd);

    var buf: [4096]u8 align(8) = undefined;
    while (true) {
        const nread = std.os.linux.getdents64(fd, &buf, buf.len);
        const err = std.os.linux.errno(nread);
        if (err != .SUCCESS or nread == 0) break;
        var pos: usize = 0;
        while (pos + @sizeOf(LinuxDirent64Prefix) <= nread) {
            const hdr: *const LinuxDirent64Prefix = @ptrCast(@alignCast(&buf[pos]));
            if (hdr.d_reclen == 0 or pos + hdr.d_reclen > nread) break;
            const name_start = pos + 19;
            if (name_start < pos + hdr.d_reclen) {
                const raw_name = buf[name_start .. pos + hdr.d_reclen];
                const nul = std.mem.indexOfScalar(u8, raw_name, 0) orelse raw_name.len;
                const fname = raw_name[0..nul];
                var mod_buf: [64]u8 = undefined;
                if (parseCustomModNameFromSo(fname, &mod_buf)) |mod_name| {
                    g_state_lock.lock();
                    if (findOrAllocRecordLocked(mod_name)) |rec| {
                        if (!rec.loaded and rec.path_len == 0) {
                            var pbuf: [512]u8 = undefined;
                            if (std.fmt.bufPrint(&pbuf, "{s}/{s}", .{ dir_path, fname })) |full| {
                                rec.path_len = copyToBuf(&rec.path_buf, full);
                            } else |_| {}
                        }
                    }
                    g_state_lock.unlock();
                }
            }
            pos += hdr.d_reclen;
        }
    }
}

pub fn listPluginsJson(a: std.mem.Allocator) []u8 {
    g_state_lock.lock();
    var pdir_copy: [512]u8 = undefined;
    var ndir_copy: [512]u8 = undefined;
    const pdir_len = copyToBuf(&pdir_copy, g_plugin_dir_buf[0..g_plugin_dir_len]);
    const ndir_len = copyToBuf(&ndir_copy, g_native_lib_dir_buf[0..g_native_lib_dir_len]);
    g_state_lock.unlock();

    if (pdir_len > 0) scanDirNamesOnly(pdir_copy[0..pdir_len]);
    if (ndir_len > 0) scanDirNamesOnly(ndir_copy[0..ndir_len]);

    g_state_lock.lock();
    var snapshot: [MAX_PLUGINS]PluginRecord = g_plugins;
    g_state_lock.unlock();

    var out: std.ArrayList(u8) = .empty;
    out.append(a, '[') catch return out.toOwnedSlice(a) catch &.{};
    var first = true;
    for (&snapshot) |*rec| {
        if (!rec.in_use) continue;
        // 若磁盘上有未加载的路径，确认其仍存在
        if (!rec.loaded and rec.path_len > 0) {
            var pz: [512:0]u8 = @splat(0);
            const p = rec.path();
            if (p.len < pz.len) {
                @memcpy(pz[0..p.len], p);
                pz[p.len] = 0;
                if (!fileExistsZ(@ptrCast(&pz))) {
                    rec.path_len = 0;
                }
            }
        }
        if (!rec.loaded and !rec.from_manifest and rec.path_len == 0) continue;
        if (!first) out.append(a, ',') catch {};
        first = false;

        const mod_s = rec.modName();
        const pid_s = if (rec.id_len > 0) rec.pluginId() else mod_s;
        const pdir_s = pdir_copy[0..pdir_len];
        const path_s = rec.path();
        const source_s: []const u8 = if (path_s.len == 0)
            "none"
        else if (pdir_s.len > 0 and std.mem.startsWith(u8, path_s, pdir_s))
            "imported"
        else
            "bundled";

        out.appendSlice(a, "{\"module\":") catch {};
        writeJsonString(&out, a, mod_s) catch {};
        out.appendSlice(a, ",\"pluginId\":") catch {};
        writeJsonString(&out, a, pid_s) catch {};
        out.appendSlice(a, ",\"version\":") catch {};
        writeJsonString(&out, a, rec.version()) catch {};
        out.appendSlice(a, ",\"description\":") catch {};
        writeJsonString(&out, a, rec.description()) catch {};
        var num_buf: [32]u8 = undefined;
        const abi_s = std.fmt.bufPrint(&num_buf, "{d}", .{rec.abi_version}) catch "1";
        out.appendSlice(a, ",\"abiVersion\":") catch {};
        out.appendSlice(a, abi_s) catch {};
        out.appendSlice(a, ",\"enabled\":") catch {};
        out.appendSlice(a, if (rec.enabled) "true" else "false") catch {};
        out.appendSlice(a, ",\"kind\":") catch {};
        writeJsonString(&out, a, rec.kind.asString()) catch {};
        out.appendSlice(a, ",\"hasManifest\":") catch {};
        out.appendSlice(a, if (rec.from_manifest) "true" else "false") catch {};
        out.appendSlice(a, ",\"installDir\":") catch {};
        writeJsonString(&out, a, rec.installDir()) catch {};
        out.appendSlice(a, ",\"loaded\":") catch {};
        out.appendSlice(a, if (rec.loaded) "true" else "false") catch {};
        out.appendSlice(a, ",\"available\":") catch {};
        out.appendSlice(a, if (rec.available) "true" else "false") catch {};
        out.appendSlice(a, ",\"installed\":") catch {};
        out.appendSlice(a, if (rec.loaded or path_s.len > 0 or rec.lua_entry_len > 0) "true" else "false") catch {};
        out.appendSlice(a, ",\"source\":") catch {};
        writeJsonString(&out, a, source_s) catch {};
        out.appendSlice(a, ",\"path\":") catch {};
        writeJsonString(&out, a, path_s) catch {};
        out.appendSlice(a, ",\"error\":") catch {};
        writeJsonString(&out, a, rec.errMsg()) catch {};
        out.append(a, '}') catch {};
    }
    out.append(a, ']') catch {};
    return out.toOwnedSlice(a) catch &.{};
}

pub fn probePluginSoJson(a: std.mem.Allocator, so_path: []const u8) []u8 {
    var out: std.ArrayList(u8) = .empty;
    if (so_path.len == 0 or so_path.len >= 511) {
        out.appendSlice(a, "{\"ok\":false,\"error\":\"invalid path\"}") catch {};
        return out.toOwnedSlice(a) catch &.{};
    }

    var pz: [512:0]u8 = @splat(0);
    @memcpy(pz[0..so_path.len], so_path);
    pz[so_path.len] = 0;

    if (!fileExistsZ(@ptrCast(&pz))) {
        out.appendSlice(a, "{\"ok\":false,\"error\":\"file not found\"}") catch {};
        return out.toOwnedSlice(a) catch &.{};
    }

    const handle = dlopenZ(@ptrCast(&pz)) orelse {
        const dl_err: []const u8 = if (is_android and bionic.dlerror() != null)
            std.mem.span(bionic.dlerror().?)
        else
            "dlopen failed (ABI mismatch or missing dependency)";
        out.appendSlice(a, "{\"ok\":false,\"error\":") catch {};
        writeJsonString(&out, a, dl_err) catch {};
        out.append(a, '}') catch {};
        return out.toOwnedSlice(a) catch &.{};
    };
    defer dlcloseHandle(handle);

    if (dlsymZ(handle, "splyra_plugin_init") == null) {
        out.appendSlice(a, "{\"ok\":false,\"error\":\"missing symbol splyra_plugin_init\"}") catch {};
        return out.toOwnedSlice(a) catch &.{};
    }

    const meta_sym = dlsymZ(handle, "splyra_plugin_meta");
    const meta_ptr: ?*const SplyraPluginMeta = if (meta_sym) |sym|
        @as(PluginMetaFn, @ptrCast(@alignCast(sym)))()
    else
        null;

    if (meta_ptr) |m| {
        if (m.abi_version != ABI_VERSION) {
            out.appendSlice(a, "{\"ok\":false,\"error\":\"incompatible plugin ABI version\"}") catch {};
            return out.toOwnedSlice(a) catch &.{};
        }
    }

    var fallback_mod_buf: [64]u8 = undefined;
    const mod_name: []const u8 = if (meta_ptr) |m|
        (if (m.module_name) |mn| std.mem.span(mn) else "Custom")
    else blk: {
        const slash = std.mem.lastIndexOfScalar(u8, so_path, '/');
        const fname = if (slash) |s| so_path[s + 1 ..] else so_path;
        if (parseCustomModNameFromSo(fname, &fallback_mod_buf)) |parsed| {
            break :blk parsed;
        }
        break :blk "Custom";
    };

    const plugin_id: []const u8 = if (meta_ptr) |m|
        (if (m.plugin_id) |pid| std.mem.span(pid) else mod_name)
    else
        mod_name;
    const version: []const u8 = if (meta_ptr) |m|
        (if (m.version) |v| std.mem.span(v) else "0.1.0")
    else
        "0.1.0";
    const desc: []const u8 = if (meta_ptr) |m|
        (if (m.description) |d| std.mem.span(d) else "")
    else
        "";
    const abi_ver: u32 = if (meta_ptr) |m| m.abi_version else ABI_VERSION;

    out.appendSlice(a, "{\"ok\":true,\"module\":") catch {};
    writeJsonString(&out, a, mod_name) catch {};
    out.appendSlice(a, ",\"pluginId\":") catch {};
    writeJsonString(&out, a, plugin_id) catch {};
    out.appendSlice(a, ",\"version\":") catch {};
    writeJsonString(&out, a, version) catch {};
    out.appendSlice(a, ",\"description\":") catch {};
    writeJsonString(&out, a, desc) catch {};
    var num_buf: [16]u8 = undefined;
    const abi_s = std.fmt.bufPrint(&num_buf, "{d}", .{abi_ver}) catch "1";
    out.appendSlice(a, ",\"abiVersion\":") catch {};
    out.appendSlice(a, abi_s) catch {};
    const manifest_sym = dlsymZ(handle, "splyra_plugin_manifest_json");
    if (manifest_sym) |msym| {
        if (@as(PluginManifestJsonFn, @ptrCast(@alignCast(msym)))()) |mj_ptr| {
            const mj_slice = std.mem.span(mj_ptr);
            if (mj_slice.len > 0 and mj_slice.len <= 16384) {
                out.appendSlice(a, ",\"manifestJson\":") catch {};
                writeJsonString(&out, a, mj_slice) catch {};
            }
        }
    }
    out.append(a, '}') catch {};
    return out.toOwnedSlice(a) catch &.{};
}

// ==================== 单元测试 ====================

var g_test_reset_counter: u32 = 0;

fn testResetCb(user: ?*anyopaque) callconv(.c) void {
    if (user) |p| {
        const ptr: *u32 = @ptrCast(@alignCast(p));
        ptr.* += 1;
    }
}

test "plugin_loader HostApi size, graceful fallback, and reset callbacks" {
    const builtins = @import("../lua_api/builtins.zig");
    try std.testing.expectEqual(@as(u32, ABI_VERSION), g_host_api.abi_version);
    try std.testing.expectEqual(@as(u32, @sizeOf(SplyraHostApi)), g_host_api.struct_size);

    const L = lua.luaL_newstate() orelse return error.LuaInitFailed;
    defer lua.lua_close(L);
    lua.luaL_openlibs(L);
    builtins.register(L);
    setRuntimeMode(RUNTIME_SANDBOX);
    register(L);

    g_test_reset_counter = 0;
    try std.testing.expectEqual(@as(c_int, 1), g_host_api.register_reset_cb(testResetCb, &g_test_reset_counter));

    const script =
        \\local Emu = require("Emu")
        \\assert(Splyra.runtimeMode() == "sandbox")
        \\assert(Emu.isAvailable() == false)
        \\assert(require("Ebpf").isAvailable() == false)
        \\assert(require("Trace").isAvailable() == false)
        \\local r, err = Emu.new("arm64")
        \\assert(r == nil and type(err) == "string" and err:find("unavailable") ~= nil)
        \\local list = Splyra.plugins()
        \\assert(type(list) == "table")
        \\Splyra.reset()
        \\assert(require("Emu").isAvailable() == false)
    ;
    if (lua.luaL_loadbuffer(L, script.ptr, script.len, "=plugin_test") != lua.LUA_OK or
        lua.lua_pcall(L, 0, 0, 0) != lua.LUA_OK)
    {
        var err_len: usize = 0;
        const ep = lua.lua_tolstring(L, -1, &err_len);
        std.debug.print("Lua plugin test error: {s}\n", .{if (ep != null) ep[0..err_len] else "?"});
        return error.LuaTestFailed;
    }
    try std.testing.expectEqual(@as(u32, 1), g_test_reset_counter);
}

test "plugin_loader manifest sync supports pure-lua, disable toggle, and mode gating" {
    const builtins = @import("../lua_api/builtins.zig");
    const tmp_path = "/tmp/splyra_demo_lua_plugin_test.lua";
    const tmp_z: [*:0]const u8 = "/tmp/splyra_demo_lua_plugin_test.lua";
    const lua_src =
        \\local ctx = ...
        \\return {
        \\  isAvailable = function() return true end,
        \\  pluginId = ctx.pluginId,
        \\  module = ctx.module,
        \\  assetsDir = ctx.assetsDir,
        \\  configPath = ctx.configPath,
        \\  add = function(a, b) return a + b end,
        \\}
    ;

    const create_rc = std.os.linux.openat(
        std.os.linux.AT.FDCWD,
        tmp_z,
        .{ .ACCMODE = .WRONLY, .CREAT = true, .TRUNC = true, .CLOEXEC = true },
        0o644,
    );
    try std.testing.expectEqual(std.os.linux.E.SUCCESS, std.os.linux.errno(create_rc));
    const fd: i32 = @intCast(create_rc);
    _ = std.os.linux.write(fd, lua_src.ptr, lua_src.len);
    _ = std.os.linux.close(fd);
    defer _ = std.os.linux.unlink(tmp_z);

    const L = lua.luaL_newstate() orelse return error.LuaInitFailed;
    defer lua.lua_close(L);
    lua.luaL_openlibs(L);
    builtins.register(L);
    setRuntimeMode(RUNTIME_SANDBOX);
    register(L);

    // 1. Sync enabled pure-lua plugin
    const sync_on = "[{\"module\":\"DemoLua\",\"pluginId\":\"dev.test.demolua\",\"version\":\"1.0.0\",\"kind\":\"lua\",\"enabled\":true,\"modes\":[\"sandbox\"],\"luaEntry\":\"" ++ tmp_path ++ "\",\"installDir\":\"/tmp\",\"assetsDir\":\"/tmp/assets\",\"configPath\":\"/tmp/cfg.json\"}]";
    syncManifestsJson(sync_on);
    refreshLuaPreloads(L);

    const check_on =
        \\local Demo = require("DemoLua")
        \\assert(Demo.isAvailable() == true)
        \\assert(Demo.pluginId == "dev.test.demolua")
        \\assert(Demo.module == "DemoLua")
        \\assert(Demo.assetsDir == "/tmp/assets")
        \\assert(Demo.configPath == "/tmp/cfg.json")
        \\assert(Demo.add(19, 23) == 42)
        \\local list = Splyra.plugins()
        \\assert(type(list) == "table" and #list >= 1)
    ;
    try std.testing.expectEqual(lua.LUA_OK, lua.luaL_loadbuffer(L, check_on.ptr, check_on.len, "=on"));
    try std.testing.expectEqual(lua.LUA_OK, lua.lua_pcall(L, 0, 0, 0));

    // 2. Disable plugin -> evicted from package.loaded and returns unavailable stub
    const sync_off = "[{\"module\":\"DemoLua\",\"pluginId\":\"dev.test.demolua\",\"version\":\"1.0.0\",\"kind\":\"lua\",\"enabled\":false,\"modes\":[\"sandbox\"],\"luaEntry\":\"" ++ tmp_path ++ "\"}]";
    syncManifestsJson(sync_off);
    refreshLuaPreloads(L);

    const check_off =
        \\local Demo = require("DemoLua")
        \\local ok, err = Demo.isAvailable()
        \\assert(ok == false and type(err) == "string" and err:find("disabled") ~= nil)
    ;
    try std.testing.expectEqual(lua.LUA_OK, lua.luaL_loadbuffer(L, check_off.ptr, check_off.len, "=off"));
    try std.testing.expectEqual(lua.LUA_OK, lua.lua_pcall(L, 0, 0, 0));

    // 3. Enable but restrict modes to inject only -> unavailable in sandbox
    const sync_mode = "[{\"module\":\"DemoLua\",\"pluginId\":\"dev.test.demolua\",\"version\":\"1.0.0\",\"kind\":\"lua\",\"enabled\":true,\"modes\":[\"inject\"],\"luaEntry\":\"" ++ tmp_path ++ "\"}]";
    syncManifestsJson(sync_mode);
    refreshLuaPreloads(L);

    const check_mode =
        \\local Demo = require("DemoLua")
        \\local ok, err = Demo.isAvailable()
        \\assert(ok == false and type(err) == "string" and err:find("mode") ~= nil)
    ;
    try std.testing.expectEqual(lua.LUA_OK, lua.luaL_loadbuffer(L, check_mode.ptr, check_mode.len, "=mode"));
    try std.testing.expectEqual(lua.LUA_OK, lua.lua_pcall(L, 0, 0, 0));

    // Clean up test manifest entry
    syncManifestsJson("[]");
    refreshLuaPreloads(L);

    // 4. Helper bridge gracefully degrades when no host JNI bridge is attached
    const check_helpers =
        \\assert(type(Splyra.startHelper) == "function")
        \\assert(type(Splyra.stopHelper) == "function")
        \\assert(type(Splyra.helpers) == "function")
        \\assert(type(Splyra.execHelper) == "function")
        \\local h, herr = Splyra.startHelper("dev.test.demolua", "daemon")
        \\assert(h == nil and type(herr) == "string" and herr:find("Host Sandbox") ~= nil)
        \\local ok, serr = Splyra.stopHelper("dev.test.demolua", "daemon")
        \\assert(ok == false and type(serr) == "string")
        \\local list = Splyra.helpers()
        \\assert(type(list) == "table" and #list == 0)
        \\local ec, eerr = Splyra.execHelper("dev.test.demolua", "tool")
        \\assert(ec == nil and type(eerr) == "string")
    ;
    try std.testing.expectEqual(lua.LUA_OK, lua.luaL_loadbuffer(L, check_helpers.ptr, check_helpers.len, "=helpers"));
    try std.testing.expectEqual(lua.LUA_OK, lua.lua_pcall(L, 0, 0, 0));
}
