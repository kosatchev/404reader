-- Preserve HTML section destinations in the RTF output.
local function marker(identifier)
  if not identifier:match("^[%w_%-]+$") then error("Unsupported bookmark identifier: " .. identifier) end
  return pandoc.RawInline("rtf", "{\\*\\bkmkstart " .. identifier .. "}{\\*\\bkmkend " .. identifier .. "}")
end
function Div(el)
  if FORMAT == "rtf" and el.identifier ~= "" then
    local first = el.content[1]
    if first and first.t == "Header" then
      first.content:insert(1, marker(el.identifier))
    else
      el.content:insert(1, pandoc.Plain({marker(el.identifier)}))
    end
  end
  return el
end
