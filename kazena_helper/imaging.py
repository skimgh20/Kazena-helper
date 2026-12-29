"""외부 패키지 없이 쓰는 최소 이미지 처리.

캡처(BMP) -> 미리보기(PPM)/저장·OCR(PNG) 변환과 영역 자르기를 담당한다.
픽셀은 RGB 바이트열(행 우선, 위에서 아래)로 들고 다닌다.
"""

import struct
import zlib

# 깨진/악의적인 파일이 거대한 크기를 선언해 메모리를 터뜨리지 않게 막는다.
MAX_PIXELS = 40_000_000  # 4천만 픽셀 (예: 8000x5000)
# 파일 읽기 상한. 캡처 PNG/BMP는 보통 수 MB라 64MiB면 충분하고,
# 거대한 파일을 통째로 메모리에 올리는 일을 막는다.
MAX_IMAGE_FILE_BYTES = 64 * 1024 * 1024

# v0.5.1: OCR 전 자동 확대 기준.
# 미러링 창을 작게 해 두면 글자가 작아져 인식률이 떨어지므로,
# 가로가 1100px 미만이거나 세로가 620px 미만이면 부드럽게 확대해서 OCR에 넘긴다.
OCR_MIN_WIDTH = 1100
OCR_MIN_HEIGHT = 620
OCR_MIN_SCALE = 2.0
OCR_MAX_SCALE = 6.0
# 이미 이만큼 큰 이미지는(예: ADB로 받은 폰 원본 1080×2400 = 2.6M픽셀)
# 세로/가로 한 치수가 기준에 걸려도 굳이 확대하지 않는다.
OCR_SKIP_UPSCALE_PIXELS = 2_000_000


def _check_size(width, height):
    if width <= 0 or height <= 0 or width * height > MAX_PIXELS:
        raise ImageError("이미지 크기가 너무 크거나 잘못됐어.")


class ImageError(Exception):
    """이미지를 읽거나 변환할 수 없을 때. 메시지는 화면에 그대로 보여준다."""


class PixelImage:
    def __init__(self, width, height, rgb):
        if width <= 0 or height <= 0:
            raise ImageError("이미지 크기가 잘못됐어.")
        if len(rgb) != width * height * 3:
            raise ImageError("이미지 데이터 길이가 크기와 맞지 않아.")
        self.width = width
        self.height = height
        self.rgb = bytes(rgb)

    def crop(self, x0, y0, x1, y1):
        """영역 자르기. 좌표는 이미지 안으로 잘라 맞춘다."""
        x0, x1 = sorted((int(x0), int(x1)))
        y0, y1 = sorted((int(y0), int(y1)))
        x0 = max(0, min(x0, self.width - 1))
        y0 = max(0, min(y0, self.height - 1))
        x1 = max(x0 + 1, min(x1, self.width))
        y1 = max(y0 + 1, min(y1, self.height))
        rows = []
        stride = self.width * 3
        for y in range(y0, y1):
            start = y * stride + x0 * 3
            rows.append(self.rgb[start:start + (x1 - x0) * 3])
        return PixelImage(x1 - x0, y1 - y0, b"".join(rows))

    def scaled_to_fit(self, max_w, max_h):
        """미리보기용 축소(최근접). 원본보다 키우지는 않는다."""
        if self.width <= max_w and self.height <= max_h:
            return self, 1.0
        scale = min(max_w / self.width, max_h / self.height)
        new_w = max(1, int(self.width * scale))
        new_h = max(1, int(self.height * scale))
        out = bytearray(new_w * new_h * 3)
        for y in range(new_h):
            src_y = min(self.height - 1, int(y / scale))
            src_row = src_y * self.width * 3
            dst_row = y * new_w * 3
            for x in range(new_w):
                src_x = min(self.width - 1, int(x / scale))
                s = src_row + src_x * 3
                d = dst_row + x * 3
                out[d:d + 3] = self.rgb[s:s + 3]
        return PixelImage(new_w, new_h, bytes(out)), scale

    def to_ppm(self):
        header = f"P6\n{self.width} {self.height}\n255\n".encode("ascii")
        return header + self.rgb

    def to_png(self):
        def chunk(tag, payload):
            body = tag + payload
            return struct.pack(">I", len(payload)) + body + struct.pack(
                ">I", zlib.crc32(body) & 0xFFFFFFFF
            )

        ihdr = struct.pack(">IIBBBBB", self.width, self.height, 8, 2, 0, 0, 0)
        stride = self.width * 3
        raw = b"".join(
            b"\x00" + self.rgb[y * stride:(y + 1) * stride]
            for y in range(self.height)
        )
        return (
            b"\x89PNG\r\n\x1a\n"
            + chunk(b"IHDR", ihdr)
            + chunk(b"IDAT", zlib.compress(raw, 6))
            + chunk(b"IEND", b"")
        )

    def save_png(self, path):
        with open(path, "wb") as f:
            f.write(self.to_png())


def decode_bmp(data):
    """BMP(24/32bpp, 무압축) 디코드. 캡처 결과와 파일 열기에 쓴다."""
    if len(data) < 54 or data[:2] != b"BM":
        raise ImageError("BMP 파일이 아니야.")
    pixel_offset = struct.unpack_from("<I", data, 10)[0]
    header_size = struct.unpack_from("<I", data, 14)[0]
    if header_size < 40:
        raise ImageError("지원하지 않는 BMP 형식이야.")
    width = struct.unpack_from("<i", data, 18)[0]
    height = struct.unpack_from("<i", data, 22)[0]
    planes, bpp = struct.unpack_from("<HH", data, 26)
    compression = struct.unpack_from("<I", data, 30)[0]
    if planes != 1 or bpp not in (24, 32) or compression != 0:
        raise ImageError(f"지원하지 않는 BMP 형식이야 (bpp={bpp}, 압축={compression}).")
    if width <= 0 or height == 0:
        raise ImageError("BMP 크기가 잘못됐어.")
    _check_size(width, abs(height))
    top_down = height < 0
    height = abs(height)
    bytes_per_px = bpp // 8
    row_stride = ((width * bytes_per_px + 3) // 4) * 4
    needed = pixel_offset + row_stride * height
    if len(data) < needed:
        raise ImageError("BMP 데이터가 중간에 끊겼어.")
    out = bytearray(width * height * 3)
    for y in range(height):
        src_y = y if top_down else height - 1 - y
        src = pixel_offset + src_y * row_stride
        dst = y * width * 3
        for x in range(width):
            s = src + x * bytes_per_px
            d = dst + x * 3
            out[d] = data[s + 2]      # R (BMP는 BGR 순서)
            out[d + 1] = data[s + 1]  # G
            out[d + 2] = data[s]      # B
    return PixelImage(width, height, bytes(out))


def decode_png(data):
    """PNG(8비트, 그레이/RGB/RGBA/팔레트, 비인터레이스) 디코드."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ImageError("PNG 파일이 아니야.")
    pos = 8
    width = height = bit_depth = color_type = interlace = None
    palette = None
    idat = bytearray()
    while pos + 8 <= len(data):
        length = struct.unpack_from(">I", data, pos)[0]
        tag = data[pos + 4:pos + 8]
        payload = data[pos + 8:pos + 8 + length]
        if len(payload) < length:
            raise ImageError("PNG 데이터가 중간에 끊겼어.")
        if tag == b"IHDR":
            if len(payload) < 13:
                raise ImageError("PNG 헤더가 중간에 끊겼어.")
            width, height, bit_depth, color_type, _comp, _filt, interlace = struct.unpack(
                ">IIBBBBB", payload[:13]
            )
        elif tag == b"PLTE":
            palette = payload
        elif tag == b"IDAT":
            idat += payload
        elif tag == b"IEND":
            break
        pos += 12 + length
    if width is None:
        raise ImageError("PNG 헤더를 못 읽었어.")
    _check_size(width, height)
    if bit_depth != 8 or interlace != 0:
        raise ImageError("지원하지 않는 PNG 형식이야 (16비트/인터레이스).")
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(color_type)
    if channels is None:
        raise ImageError(f"지원하지 않는 PNG 색 형식이야 (type={color_type}).")
    stride_expected = width * {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(color_type, 4)
    try:
        # 압축 폭탄 방지: 필요한 양보다 많이 풀리지 않게 상한을 둔다.
        limit = (stride_expected + 1) * height
        decomp = zlib.decompressobj()
        raw = decomp.decompress(bytes(idat), limit + 1)
        if len(raw) > limit:
            raise ImageError("PNG 픽셀 데이터가 선언된 크기보다 많아.")
    except zlib.error:
        raise ImageError("PNG 압축을 풀 수 없어.")
    stride = width * channels
    if len(raw) < (stride + 1) * height:
        raise ImageError("PNG 픽셀 데이터가 모자라.")
    # 필터 해제
    rows = []
    prev = bytearray(stride)
    p = 0
    for _y in range(height):
        ftype = raw[p]
        line = bytearray(raw[p + 1:p + 1 + stride])
        p += stride + 1
        if ftype == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + (left + prev[i]) // 2) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = line[i - channels] if i >= channels else 0
                b = prev[i]
                c = prev[i - channels] if i >= channels else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pred = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pred) & 0xFF
        elif ftype != 0:
            raise ImageError("PNG 필터 형식을 모르겠어.")
        rows.append(bytes(line))
        prev = line
    out = bytearray(width * height * 3)
    for y, row in enumerate(rows):
        dst = y * width * 3
        for x in range(width):
            s = x * channels
            d = dst + x * 3
            if color_type == 0 or color_type == 4:      # 그레이(+알파)
                out[d] = out[d + 1] = out[d + 2] = row[s]
            elif color_type == 3:                        # 팔레트
                idx = row[s] * 3
                if palette is None or idx + 2 >= len(palette):
                    raise ImageError("PNG 팔레트가 잘못됐어.")
                out[d:d + 3] = palette[idx:idx + 3]
            else:                                        # RGB / RGBA
                out[d:d + 3] = row[s:s + 3]
    return PixelImage(width, height, bytes(out))


def decode_png_bytes(data):
    """PNG 바이트를 PixelImage로 디코드한다 (v0.5.1).

    ``adb exec-out screencap -p``가 내는 8비트 RGB/RGBA 비인터레이스 PNG
    (필터 0~4)를 포함해 decode_png이 읽는 형식을 모두 지원한다.
    시그니처가 깨졌거나 중간에 끊긴 데이터는 ImageError로 알린다.
    """
    if not isinstance(data, (bytes, bytearray, memoryview)):
        raise ImageError("PNG 데이터가 바이트 형식이 아니야.")
    raw = bytes(data)
    if len(raw) < 8 or raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise ImageError("PNG 데이터가 아니거나 시그니처가 깨졌어.")
    try:
        return decode_png(raw)
    except ImageError:
        raise
    except (struct.error, IndexError, ValueError, TypeError, zlib.error) as exc:
        raise ImageError(f"PNG 데이터가 손상됐어: {exc}")


def _lerp_table(src_len, dst_len):
    """bilinear 확대용 좌표표. 각 출력 픽셀의 (왼쪽, 오른쪽, 가중치 0~255)."""
    max_idx = src_len - 1
    ratio = src_len / float(dst_len)
    table = []
    for d in range(dst_len):
        s = (d + 0.5) * ratio - 0.5
        if s <= 0 or max_idx <= 0:
            table.append((0, 0, 0))
        elif s >= max_idx:
            table.append((max_idx, max_idx, 0))
        else:
            i0 = int(s)
            frac = int((s - i0) * 256)
            if frac < 0:
                frac = 0
            elif frac > 255:
                frac = 255
            table.append((i0, min(max_idx, i0 + 1), frac))
    return table


def upscale(image, factor, max_pixels=None):
    """순수 파이썬 bilinear 부드러운 확대 (v0.5.1).

    factor <= 1이면 원본을 그대로 돌려준다. 결과가 MAX_PIXELS(또는 max_pixels)를
    넘지 않도록 배율을 자동으로 낮추며, 상한 안에서 1배도 못 키우면 원본을 돌려준다.
    """
    try:
        factor = float(factor)
    except (TypeError, ValueError):
        raise ImageError("확대 배율이 잘못됐어.")
    if not (factor > 1.0):
        return image
    limit = MAX_PIXELS if max_pixels is None else int(max_pixels)
    src_pixels = image.width * image.height
    if src_pixels <= 0 or src_pixels >= limit:
        return image
    max_factor = (limit / float(src_pixels)) ** 0.5
    factor = min(factor, max_factor)
    if not (factor > 1.0):
        return image
    new_w = max(image.width, int(image.width * factor))
    new_h = max(image.height, int(image.height * factor))
    while new_w * new_h > limit:
        if new_w >= new_h and new_w > image.width:
            new_w -= 1
        elif new_h > image.height:
            new_h -= 1
        else:
            return image
    if new_w == image.width and new_h == image.height:
        return image

    xs = _lerp_table(image.width, new_w)
    ys = _lerp_table(image.height, new_h)
    src = image.rgb
    src_stride = image.width * 3
    out_w3 = new_w * 3
    out = bytearray(new_w * new_h * 3)
    row_cache = {}

    def hrow(sy):
        """원본 sy행을 가로로 보간해 new_w 폭 행을 만든다."""
        cached = row_cache.get(sy)
        if cached is not None:
            return cached
        base = sy * src_stride
        line = bytearray(out_w3)
        for x, (i0, i1, frac) in enumerate(xs):
            a = base + i0 * 3
            d = x * 3
            if frac == 0 or i1 == i0:
                line[d] = src[a]
                line[d + 1] = src[a + 1]
                line[d + 2] = src[a + 2]
            else:
                b = base + i1 * 3
                inv = 256 - frac
                line[d] = (src[a] * inv + src[b] * frac + 128) >> 8
                line[d + 1] = (src[a + 1] * inv + src[b + 1] * frac + 128) >> 8
                line[d + 2] = (src[a + 2] * inv + src[b + 2] * frac + 128) >> 8
        row_cache[sy] = line
        return line

    for y, (j0, j1, fy) in enumerate(ys):
        top = hrow(j0)
        dst = y * out_w3
        if fy == 0 or j1 == j0:
            out[dst:dst + out_w3] = top
        else:
            bottom = hrow(j1)
            inv = 256 - fy
            for i in range(out_w3):
                out[dst + i] = (top[i] * inv + bottom[i] * fy + 128) >> 8
    return PixelImage(new_w, new_h, bytes(out))


def prepare_for_ocr(image, min_width=OCR_MIN_WIDTH, min_height=OCR_MIN_HEIGHT,
                    min_scale=OCR_MIN_SCALE, max_scale=OCR_MAX_SCALE,
                    max_pixels=None):
    """OCR에 넘길 이미지 준비 (v0.5.1).

    가로 < 1100 또는 세로 < 620인 작은 캡처는 최소 2배 이상(기준 크기를 넘도록)
    부드럽게 확대한다. 이미 충분히 큰 이미지는 원본 객체를 그대로 돌려준다.
    확대 결과는 MAX_PIXELS 상한을 넘지 않게 배율을 낮춘다.
    원본 image는 건드리지 않으므로 미리보기·드래그 좌표계는 그대로 유효하다.
    """
    if image.width >= min_width and image.height >= min_height:
        return image
    limit = MAX_PIXELS if max_pixels is None else int(max_pixels)
    if image.width * image.height >= OCR_SKIP_UPSCALE_PIXELS:
        # 폰 원본(1080×2400 등)처럼 이미 큰 이미지는 확대하지 않는다.
        return image
    need = max(
        float(min_scale),
        float(min_width) / max(1, image.width),
        float(min_height) / max(1, image.height),
    )
    need = min(need, float(max_scale))
    return upscale(image, need, max_pixels=limit)


def decode_ppm(data):
    """PPM/PGM(P6/P5, maxval 255) 디코드.

    헤더 토큰 사이 주석(#...)을 허용하고, maxval 뒤 공백 1바이트
    (CRLF는 한 묶음) 다음부터 픽셀로 본다. 첫 픽셀이 공백 바이트여도
    split으로 먹히지 않게 직접 스캔한다.
    """
    pos = 0
    tokens = []
    while len(tokens) < 4:
        # 토큰 앞 공백·주석 건너뛰기
        while pos < len(data):
            byte = data[pos:pos + 1]
            if byte in b" \t\r\n\x0b\x0c":
                pos += 1
            elif byte == b"#":
                while pos < len(data) and data[pos:pos + 1] not in b"\r\n":
                    pos += 1
            else:
                break
        start = pos
        while pos < len(data) and data[pos:pos + 1] not in b" \t\r\n\x0b\x0c#":
            pos += 1
        if start == pos:
            raise ImageError("PPM 파일이 아니야.")
        tokens.append(data[start:pos])
    if tokens[0] not in (b"P6", b"P5"):
        raise ImageError("PPM 파일이 아니야.")
    try:
        width, height, maxval = int(tokens[1]), int(tokens[2]), int(tokens[3])
    except ValueError:
        raise ImageError("PPM 헤더가 잘못됐어.")
    if maxval != 255:
        raise ImageError("지원하지 않는 PPM 형식이야.")
    _check_size(width, height)
    # maxval 뒤 구분 공백은 정확히 1바이트(CRLF면 2바이트 한 묶음)만 소비한다.
    if data[pos:pos + 2] == b"\r\n":
        pos += 2
    elif pos < len(data) and data[pos:pos + 1] in b" \t\r\n\x0b\x0c":
        pos += 1
    else:
        raise ImageError("PPM 헤더가 잘못됐어.")
    pixels = data[pos:]
    if tokens[0] == b"P6":
        if len(pixels) < width * height * 3:
            raise ImageError("PPM 픽셀 데이터가 모자라.")
        return PixelImage(width, height, pixels[:width * height * 3])
    if len(pixels) < width * height:
        raise ImageError("PGM 픽셀 데이터가 모자라.")
    out = bytearray(width * height * 3)
    for i, v in enumerate(pixels[:width * height]):
        out[i * 3] = out[i * 3 + 1] = out[i * 3 + 2] = v
    return PixelImage(width, height, bytes(out))


def load_image_file(path):
    """확장자/시그니처로 PNG·BMP·PPM 파일을 읽는다."""
    with open(path, "rb") as f:
        data = f.read(MAX_IMAGE_FILE_BYTES + 1)
    if len(data) > MAX_IMAGE_FILE_BYTES:
        raise ImageError(
            f"이미지 파일이 너무 커 ({MAX_IMAGE_FILE_BYTES // (1024 * 1024)}MB 상한).")
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        return decode_png(data)
    if data[:2] == b"BM":
        return decode_bmp(data)
    if data[:2] in (b"P6", b"P5"):
        return decode_ppm(data)
    raise ImageError("지원하는 이미지는 PNG·BMP·PPM 이야. 캡처 저장 버튼으로 저장한 PNG를 열어줘.")
