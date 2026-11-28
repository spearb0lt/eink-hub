--[[--
Daily Paper: fetch today's EPUB from an eink-hub GitHub Pages site.

On KOReader start and on resume (at most once every 20 minutes) it reads
<site>/daily/latest.json and, if that day's EPUB is not on the device yet,
downloads it into the Daily Paper folder and keeps the newest 7 issues.
Also adds "Daily Paper" to the Tools menu and a Dispatcher action
("Daily Paper: fetch today's issue") for gestures/profiles.

@module koplugin.DailyPaper
--]]--

local ConfirmBox = require("ui/widget/confirmbox")
local DataStorage = require("datastorage")
local Dispatcher = require("dispatcher")
local InfoMessage = require("ui/widget/infomessage")
local NetworkMgr = require("ui/network/manager")
local UIManager = require("ui/uimanager")
local WidgetContainer = require("ui/widget/container/widgetcontainer")
local JSON = require("json")
local http = require("socket.http")
local lfs = require("libs/libkoreader-lfs")
local logger = require("logger")
local ltn12 = require("ltn12")
local socket = require("socket")
local socketutil = require("socketutil")
local _ = require("gettext")
local T = require("ffi/util").template

local SITE = "https://spearb0lt.github.io/eink-hub"
local KEEP = 7
local AUTO_INTERVAL = 20 * 60 -- seconds between automatic checks

-- module level, shared by the FileManager and Reader instances of the plugin
local last_auto_check = 0
local busy = false

local DailyPaper = WidgetContainer:extend{
    name = "dailypaper",
    is_doc_only = false,
}

local function defaultDir()
    if lfs.attributes("/sdcard/Books", "mode") == "directory" then
        return "/sdcard/Books/Daily Paper"
    end
    return DataStorage:getFullDataDir() .. "/dailypaper"
end

function DailyPaper:init()
    self.settings = G_reader_settings:readSetting("dailypaper", {})
    if self.settings.auto == nil then self.settings.auto = true end
    self.dir = self.settings.dir or defaultDir()
    self:onDispatcherRegisterActions()
    self.ui.menu:registerToMainMenu(self)
    self:scheduleAuto(4)
end

function DailyPaper:onDispatcherRegisterActions()
    Dispatcher:registerAction("dailypaper_fetch", {
        category = "none", event = "DailyPaperFetch",
        title = _("Daily Paper: fetch today's issue"), general = true,
    })
end

function DailyPaper:addToMainMenu(menu_items)
    menu_items.dailypaper = {
        text = _("Daily Paper"),
        sorting_hint = "tools",
        sub_item_table = {
            {
                text = _("Fetch today's issue"),
                callback = function() self:onDailyPaperFetch() end,
            },
            {
                text = _("Re-download today's issue"),
                callback = function()
                    NetworkMgr:runWhenOnline(function() self:fetch(true, true) end)
                end,
            },
            {
                text = _("Open Daily Paper folder"),
                callback = function() self:openFolder() end,
            },
            {
                text = _("Fetch automatically on start/resume"),
                checked_func = function() return self.settings.auto end,
                callback = function()
                    self.settings.auto = not self.settings.auto
                    G_reader_settings:saveSetting("dailypaper", self.settings)
                end,
            },
        },
    }
end

function DailyPaper:onDailyPaperFetch()
    NetworkMgr:runWhenOnline(function() self:fetch(true, false) end)
    return true
end

function DailyPaper:onResume()
    self:scheduleAuto(3)
end

function DailyPaper:scheduleAuto(delay)
    if not self.settings.auto then return end
    UIManager:scheduleIn(delay, function()
        if busy or os.time() - last_auto_check < AUTO_INTERVAL then return end
        if not NetworkMgr:isOnline() then return end -- never pop Wi-Fi prompts automatically
        last_auto_check = os.time()
        self:fetch(false, false)
    end)
end

local function httpGet(url, sink)
    socketutil:set_timeout(socketutil.FILE_BLOCK_TIMEOUT, socketutil.FILE_TOTAL_TIMEOUT)
    local code, headers, status = socket.skip(1, http.request{
        url = url,
        headers = { ["Accept-Encoding"] = "identity", ["Cache-Control"] = "no-cache" },
        sink = sink,
    })
    socketutil:reset_timeout()
    return code, headers, status
end

function DailyPaper:getLatest()
    local body = {}
    -- the query string defeats stale caches between GitHub Pages and the device
    local code, _h, status = httpGet(SITE .. "/daily/latest.json?t=" .. os.time(), ltn12.sink.table(body))
    if code ~= 200 then
        return nil, status or code or "network unreachable"
    end
    local ok, info = pcall(JSON.decode, table.concat(body))
    if not ok or type(info) ~= "table" or type(info.file) ~= "string" or not info.file:match("^[%w%._-]+%.epub$") then
        return nil, "bad latest.json"
    end
    return info
end

function DailyPaper:prune()
    local files = {}
    for f in lfs.dir(self.dir) do
        if f:match("^daily%-paper%-%d%d%d%d%-%d%d%-%d%d%.epub$") then table.insert(files, f) end
    end
    table.sort(files) -- ISO dates sort chronologically
    for i = 1, #files - KEEP do
        local path = self.dir .. "/" .. files[i]
        os.remove(path)
        -- KOReader keeps per-book metadata in a .sdr folder next to the book; leave it, it's tiny
        logger.info("DailyPaper: pruned", path)
    end
end

function DailyPaper:fetch(interactive, force)
    if busy then return end
    busy = true
    local ok, err = pcall(function() self:_fetch(interactive, force) end)
    busy = false
    if not ok then
        logger.warn("DailyPaper: error", err)
        if interactive then
            UIManager:show(InfoMessage:new{ text = T(_("Daily Paper failed:\n%1"), tostring(err)) })
        end
    end
end

function DailyPaper:_fetch(interactive, force)
    local info, err = self:getLatest()
    if not info then
        logger.warn("DailyPaper: latest.json:", err)
        if interactive then
            UIManager:show(InfoMessage:new{ text = T(_("Could not reach the Daily Paper site:\n%1"), tostring(err)) })
        end
        return
    end
    if lfs.attributes(self.dir, "mode") ~= "directory" then
        lfs.mkdir(self.dir)
    end
    local path = self.dir .. "/" .. info.file
    if lfs.attributes(path, "mode") == "file" and not force then
        if interactive then self:offerOpen(path, T(_("You already have %1."), info.title or info.file)) end
        return
    end
    local tmp = path .. ".part"
    local fh = io.open(tmp, "wb")
    if not fh then error("cannot write to " .. self.dir) end
    local code, _h, status = httpGet(SITE .. "/daily/" .. info.file, ltn12.sink.file(fh))
    if code ~= 200 then
        os.remove(tmp)
        error(T("download failed: %1", tostring(status or code)))
    end
    os.remove(path)
    assert(os.rename(tmp, path))
    logger.info("DailyPaper: saved", path)
    self:prune()
    self:offerOpen(path, T(_("%1 is ready."), info.title or info.file))
end

function DailyPaper:offerOpen(path, msg)
    if self.ui.document then
        -- reading something: don't interrupt with a dialog
        UIManager:show(InfoMessage:new{ text = msg .. "\n" .. _("(Tools → Daily Paper)"), timeout = 4 })
        return
    end
    UIManager:show(ConfirmBox:new{
        text = msg,
        ok_text = _("Read now"),
        ok_callback = function()
            if self.ui.openFile then
                self.ui:openFile(path)
            else
                local ReaderUI = require("apps/reader/readerui")
                ReaderUI:showReader(path)
            end
        end,
    })
end

function DailyPaper:openFolder()
    if lfs.attributes(self.dir, "mode") ~= "directory" then lfs.mkdir(self.dir) end
    if self.ui.file_chooser then
        self.ui.file_chooser:changeToPath(self.dir)
    else
        local FileManager = require("apps/filemanager/filemanager")
        if self.ui.onClose then self.ui:onClose() end
        FileManager:showFiles(self.dir)
    end
end

return DailyPaper
