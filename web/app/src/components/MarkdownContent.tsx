import React from 'react';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { useNavigate } from 'react-router-dom';
import { extractFlightNo } from '../utils/chatToolActions';

const FLIGHT_LINK_STYLE: React.CSSProperties = {
  cursor: 'pointer',
  color: '#1677ff',
  textDecoration: 'underline',
};

/**
 * 递归从 React children 中提取纯文本内容。
 * 用于处理 react-markdown 将 `**text**` 解析为 <strong> 元素的情况。
 * 例如：children = [<strong>EU2511</strong>] → "EU2511"
 */
function getTextFromChildren(children: React.ReactNode): string {
  if (children == null || children === false) return '';
  if (typeof children === 'string') return children;
  if (typeof children === 'number') return String(children);
  if (Array.isArray(children)) {
    return children.map(getTextFromChildren).join('');
  }
  if (React.isValidElement(children)) {
    return getTextFromChildren(children.props.children);
  }
  return '';
}

/**
 * 将文本中的航班号部分包装为可点击链接，点击后跳转到航班追踪页面。
 * 用于 p / li / td 等节点的 children 处理。
 */
function renderTextWithFlightLinks(
  text: string,
  navigate: (path: string) => void,
  keyPrefix: string
): React.ReactNode[] {
  const parts: React.ReactNode[] = [];
  // 匹配 IATA 航班号：2 位航司代码（2 字母 / 字母+数字 / 数字+字母）+ 3-4 位航班序号
  // 例如：CA1234（2 字母）、A51234（字母+数字）、7C9025（数字+字母，济州航空）、8L7524（祥鹏航空）
  const regex = /\b(?:[a-z]{2}|[a-z]\d|\d[a-z])\d{3,4}\b/gi;
  let lastIndex = 0;
  let match: RegExpExecArray | null;
  let i = 0;
  while ((match = regex.exec(text)) !== null) {
    if (match.index > lastIndex) {
      parts.push(text.slice(lastIndex, match.index));
    }
    const flightNo = match[0].toUpperCase();
    parts.push(
      <a
        key={`${keyPrefix}-flight-${i++}`}
        onClick={(e) => {
          e.preventDefault();
          navigate(`/flight-tracker?flightNo=${encodeURIComponent(flightNo)}`);
        }}
        onKeyDown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            navigate(`/flight-tracker?flightNo=${encodeURIComponent(flightNo)}`);
          }
        }}
        role="button"
        tabIndex={0}
        style={FLIGHT_LINK_STYLE}
      >
        {flightNo}
      </a>
    );
    lastIndex = match.index + match[0].length;
  }
  if (lastIndex < text.length) {
    parts.push(text.slice(lastIndex));
  }
  return parts;
}

/**
 * 处理可能为字符串、字符串数组或 React 节点的 children，
 * 将其中的字符串部分用 renderTextWithFlightLinks 包装。
 */
function processChildren(
  children: React.ReactNode,
  navigate: (path: string) => void,
  keyPrefix: string
): React.ReactNode {
  if (typeof children === 'string') {
    return renderTextWithFlightLinks(children, navigate, keyPrefix);
  }
  if (Array.isArray(children)) {
    return children.map((c, i) =>
      typeof c === 'string'
        ? renderTextWithFlightLinks(c, navigate, `${keyPrefix}-${i}`)
        : c
    );
  }
  return children;
}

interface MarkdownContentProps {
  content: string;
  className?: string;
}

/**
 * 将 markdown 字符串渲染为 HTML，并在 td / p / li 节点中识别航班号
 * （匹配 `\b(?:[a-z]{2}|[a-z]\d|\d[a-z])\d{3,4}\b`，支持 2 字母 / 字母+数字 / 数字+字母 IATA 航司代码），
 * 渲染为可点击链接，点击跳转 `/flight-tracker?flightNo=XXX`。
 */
export const MarkdownContent: React.FC<MarkdownContentProps> = ({ content, className }) => {
  const navigate = useNavigate();

  const components: Components = {
    p: ({ children, ...props }) => (
      <p {...props}>{processChildren(children, navigate, 'p')}</p>
    ),
    li: ({ children, ...props }) => (
      <li {...props}>{processChildren(children, navigate, 'li')}</li>
    ),
    td: ({ children, ...props }) => {
      const text = getTextFromChildren(children);
      const flightNo = extractFlightNo(text);
      if (flightNo) {
        return (
          <td {...props}>
            <a
              onClick={(e) => {
                e.preventDefault();
                navigate(`/flight-tracker?flightNo=${encodeURIComponent(flightNo)}`);
              }}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  navigate(`/flight-tracker?flightNo=${encodeURIComponent(flightNo)}`);
                }
              }}
              role="button"
              tabIndex={0}
              style={FLIGHT_LINK_STYLE}
            >
              {text}
            </a>
          </td>
        );
      }
      return <td {...props}>{children}</td>;
    },
  };

  return (
    <div className={className}>
      <ReactMarkdown remarkPlugins={[remarkGfm]} components={components}>
        {content}
      </ReactMarkdown>
    </div>
  );
};

export default MarkdownContent;
